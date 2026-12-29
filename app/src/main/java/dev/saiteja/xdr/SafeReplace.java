package dev.saiteja.xdr;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.UUID;

final class SafeReplace {
    private final ContentResolver resolver;
    private final File dir;
    SafeReplace(Context context){
        resolver=context.getContentResolver();dir=new File(context.getFilesDir(),"recovery");
        if(!dir.exists())dir.mkdirs();
    }
    File[] pending(){File[] a=dir.listFiles(f->f.getName().endsWith(".json"));return a==null?new File[0]:a;}
    JSONObject record(File j) throws Exception{return new JSONObject(new String(new AtomicFile(j).readFully(),java.nio.charset.StandardCharsets.UTF_8));}
    File backup(JSONObject j){return new File(dir,j.optString("backup"));}
    private static void syncCopy(InputStream in,File dest) throws IOException {
        try(InputStream source=in;FileOutputStream o=new FileOutputStream(dest)){
            if(source==null)throw new IOException("Photo is unavailable");
            byte[] buf=new byte[65536];long total=0;int n;
            while((n=source.read(buf))!=-1){total+=n;if(total>PhotoProcessor.MAX_BYTES)throw new IOException("File exceeds 100 MB");o.write(buf,0,n);}
            o.getFD().sync();
        }
    }
    private InputStream original(Uri u)throws IOException{return resolver.openInputStream(MediaStore.setRequireOriginal(u));}
    static byte[] digest(InputStream in)throws Exception{
        if(in==null)throw new IOException("Cannot read photo");
        MessageDigest d=MessageDigest.getInstance("SHA-256");
        try(InputStream s=in){byte[] b=new byte[65536];int n;while((n=s.read(b))!=-1)d.update(b,0,n);}
        return d.digest();
    }
    private static String hex(byte[] bytes){StringBuilder b=new StringBuilder();for(byte v:bytes)b.append(String.format(java.util.Locale.ROOT,"%02x",v&255));return b.toString();}
    private void write(Uri uri,InputStream data) throws IOException{
        try(InputStream src=data){
            ParcelFileDescriptor p=resolver.openFileDescriptor(uri,"rwt");
            if(p==null)throw new IOException("Cannot open photo for replacement");
            try(FileOutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(p)){
                byte[] b=new byte[65536];int n;while((n=src.read(b))!=-1)out.write(b,0,n);
                out.flush();out.getFD().sync();
            }
        }
    }
    private void journal(File f,JSONObject record)throws Exception{
        AtomicFile af=new AtomicFile(f);FileOutputStream o=af.startWrite();
        try{o.write(record.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));af.finishWrite(o);}
        catch(Exception ex){af.failWrite(o);throw ex;}
    }
    private void cleanup(File j,File b){new AtomicFile(j).delete();if(!b.delete())b.deleteOnExit();}
    void convert(Uri uri,String name,boolean auto,double strength)throws Exception{
        String id=UUID.randomUUID().toString();
        File b=new File(dir,id+".jpg"),j=new File(dir,id+".json"),temp=new File(dir,id+".stage");
        boolean journaled=false;
        try{
            syncCopy(original(uri),b);
            byte[] oldHash=digest(new FileInputStream(b));
            byte[] replacement=PhotoProcessor.convert(b,temp,auto,strength);
            byte[] expected=digest(new ByteArrayInputStream(replacement));
            // Check for concurrent edits BEFORE any write.
            if(!Arrays.equals(oldHash,digest(original(uri))))throw new IOException("Photo changed since it was selected");
            JSONObject r=new JSONObject().put("uri",uri.toString()).put("name",name).put("backup",b.getName()).put("sha256",hex(oldHash));
            journal(j,r);journaled=true;
            try{
                write(uri,new ByteArrayInputStream(replacement));
                if(!Arrays.equals(expected,digest(original(uri))))throw new IOException("Replacement verification failed");
            }catch(Exception error){
                try{restore(j);journaled=false;}
                catch(Exception rollback){throw new IOException("Replacement failed; original retained in Recovery",rollback);}
                throw new IOException("Replacement failed; original restored",error);
            }
            cleanup(j,b);journaled=false;
            try{resolver.notifyChange(uri,null);}catch(Exception ignored){}
        }finally{
            temp.delete();if(!journaled)b.delete();
        }
    }
    void restore(File journal)throws Exception{
        JSONObject r=record(journal);File b=backup(r);Uri uri=Uri.parse(r.getString("uri"));
        byte[] expected=digest(new FileInputStream(b));
        if(!hex(expected).equals(r.getString("sha256")))throw new IOException("Recovery backup hash mismatch; no write attempted");
        // A crash could have occurred before writing. If already equal, no write needed.
        boolean matches=false;try{matches=Arrays.equals(expected,digest(original(uri)));}catch(Exception ignored){}
        if(!matches)write(uri,new FileInputStream(b));
        if(!Arrays.equals(expected,digest(original(uri))))throw new IOException("Recovery verification failed");
        cleanup(journal,b);try{resolver.notifyChange(uri,null);}catch(Exception ignored){}
    }
    void export(File journal,Uri output)throws Exception{
        File b=backup(record(journal));
        try(InputStream in=new FileInputStream(b);OutputStream out=resolver.openOutputStream(output,"w")){
            if(out==null)throw new IOException("Cannot save recovery copy");
            byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
        }
    }
}
