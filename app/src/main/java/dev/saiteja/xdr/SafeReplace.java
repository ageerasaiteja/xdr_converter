package dev.saiteja.xdr;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.MediaStore.Images.Media;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.UUID;

final class SafeReplace {
    static final String ALBUM = Environment.DIRECTORY_PICTURES + "/XDR";
    private final ContentResolver resolver;
    private final File dir;
    SafeReplace(Context context){
        resolver=context.getContentResolver();dir=new File(context.getFilesDir(),"recovery");
        if(!dir.exists())dir.mkdirs();
    }
    File[] pending(){File[] a=dir.listFiles(f->f.getName().endsWith(".json"));return a==null?new File[0]:a;}
    File[] backups(){
        File[] files=dir.listFiles(f->f.getName().endsWith(".json") || isSaved(f));
        if(files==null)return new File[0];
        Arrays.sort(files, (a,b)->Long.compare(b.lastModified(),a.lastModified()));
        return files;
    }
    boolean isSaved(File file){return file.getName().endsWith(".saved");}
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
    // Only publish a complete, verified JPEG. A failed copy can only clean up
    // the new row returned by insert, never the source photo.
    private String saveCopy(String name,byte[] replacement,byte[] expected)throws Exception{
        ContentValues values=new ContentValues();
        values.put(Media.DISPLAY_NAME,name);
        values.put(Media.MIME_TYPE,"image/jpeg");
        values.put(Media.RELATIVE_PATH,ALBUM+"/");
        values.put(Media.IS_PENDING,1);
        Uri output=resolver.insert(Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),values);
        if(output==null)throw new IOException("Could not create a photo in "+ALBUM);
        boolean published=false;
        try{
            write(output,new ByteArrayInputStream(replacement));
            verifyBytes(output,expected);
            ContentValues publish=new ContentValues();
            publish.put(Media.IS_PENDING,0);
            if(resolver.update(output,publish,null,null)!=1)throw new IOException("Could not publish HDR photo");
            published=true;
            return verifyGallery(output,expected,replacement.length);
        }finally{
            if(!published){
                try{resolver.delete(output,null,null);}
                catch(RuntimeException ignored){/* Android expires unpublished rows. */}
            }
        }
    }

    private void verifyBytes(Uri uri,byte[] expected)throws Exception{
        if(!Arrays.equals(expected,digest(original(uri))))throw new IOException("Saved JPEG did not match");
    }

    private String verifyGallery(Uri uri,byte[] expected,long size)throws Exception{
        String[] columns={Media.DISPLAY_NAME,Media.MIME_TYPE,Media.SIZE,Media.IS_PENDING,Media.IS_TRASHED};
        // MediaStore can update the indexed size asynchronously after close.
        for(int attempt=0;attempt<12;attempt++){
            try(Cursor c=resolver.query(uri,columns,null,null,null)){
                if(c!=null && c.moveToFirst() && !c.isNull(0) && "image/jpeg".equalsIgnoreCase(c.getString(1))
                        && c.getLong(2)==size && c.getInt(3)==0 && c.getInt(4)==0){
                    verifyBytes(uri,expected);
                    return c.getString(0);
                }
            }
            Thread.sleep(250);
        }
        throw new IOException("Android could not confirm the gallery entry");
    }

    String convert(Uri uri,String name,boolean auto,double strength,boolean replace)throws Exception{
        String id=UUID.randomUUID().toString();
        File b=new File(dir,id+".jpg"),j=new File(dir,id+".json"),temp=new File(dir,id+".stage");
        boolean journaled=false;
        try{
            syncCopy(original(uri),b);
            byte[] oldHash=digest(new FileInputStream(b));
            byte[] replacement=PhotoProcessor.convert(b,temp,auto,strength);
            byte[] expected=digest(new ByteArrayInputStream(replacement));
            if(!replace)return saveCopy(name,replacement,expected);
            // Check for concurrent edits BEFORE any write.
            if(!Arrays.equals(oldHash,digest(original(uri))))throw new IOException("Photo changed since it was selected");
            JSONObject r=new JSONObject().put("uri",uri.toString()).put("name",name).put("backup",b.getName())
                    .put("sha256",hex(oldHash)).put("convertedHash",hex(expected));
            journal(j,r);journaled=true;
            try{
                write(uri,new ByteArrayInputStream(replacement));
                verifyBytes(uri,expected);
            }catch(Exception error){
                try{restore(j);journaled=false;}
                catch(Exception rollback){throw new IOException("Replacement failed; original retained in Recovery",rollback);}
                throw new IOException("Replacement failed; original restored",error);
            }
            // If indexing fails, retain the journal and let the user recover
            // the original without overwriting a potentially changed photo.
            String savedName=verifyGallery(uri,expected,replacement.length);
            markSaved(j);
            return savedName;
        }finally{
            temp.delete();if(!journaled)b.delete();
        }
    }
    private void markSaved(File journal)throws IOException{
        String name=journal.getName().replace(".json",".saved");
        Files.move(journal.toPath(),new File(dir,name).toPath());
    }
    void restore(File journal)throws Exception{
        JSONObject r=record(journal);File b=backup(r);Uri uri=Uri.parse(r.getString("uri"));
        byte[] expected=digest(new FileInputStream(b));
        if(!hex(expected).equals(r.getString("sha256")))throw new IOException("Recovery backup hash mismatch; no write attempted");
        // A crash could have occurred before writing. If already equal, no write needed.
        boolean matches=false;
        if(isSaved(journal) && r.has("convertedHash")){
            byte[] current=digest(original(uri));
            matches=Arrays.equals(expected,current);
            if(!matches && !hex(current).equals(r.getString("convertedHash")))
                throw new IOException("Photo changed after conversion. Use Export original.");
        }else{
            try{matches=Arrays.equals(expected,digest(original(uri)));}catch(Exception ignored){}
        }
        if(!matches)write(uri,new FileInputStream(b));
        verifyGallery(uri,expected,b.length());
        cleanup(journal,b);
    }
    void discardSaved(File journal)throws Exception{
        if(!isSaved(journal))throw new IOException("Unresolved recovery record");
        cleanup(journal,backup(record(journal)));
    }
    void export(File journal,Uri output)throws Exception{
        JSONObject entry=record(journal);
        File b=backup(entry);
        if(!hex(digest(new FileInputStream(b))).equals(entry.getString("sha256")))
            throw new IOException("Recovery backup hash mismatch");
        try(InputStream in=new FileInputStream(b);OutputStream out=resolver.openOutputStream(output,"w")){
            if(out==null)throw new IOException("Cannot save recovery copy");
            byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
        }
        if(!hex(digest(resolver.openInputStream(output))).equals(entry.getString("sha256")))
            throw new IOException("Could not verify the exported copy");
        // An exported original resolves a missing gallery row without losing
        // the private backup or blocking future conversions indefinitely.
        if(!isSaved(journal))markSaved(journal);
    }
}
