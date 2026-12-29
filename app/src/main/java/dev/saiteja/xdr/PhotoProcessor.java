package dev.saiteja.xdr;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.media.ExifInterface;
import java.io.*;
import java.util.Arrays;

final class PhotoProcessor {
    private static final int MAX_PIXELS=24_000_000;
    static final long MAX_BYTES=100L*1024*1024;
    static final class AlreadyHdr extends IOException { AlreadyHdr(){super("Already HDR");} }
    static void checkSize(BitmapFactory.Options o) throws IOException {
        if(o.outWidth<=0||o.outHeight<=0||(long)o.outWidth*o.outHeight>MAX_PIXELS)
            throw new IOException("Unsupported image or over 24 MP");
    }
    static byte[] convert(File original, File work, boolean auto, double stops) throws IOException {
        if(original.length()>MAX_BYTES) throw new IOException("JPEG exceeds 100 MB");
        byte[] raw=java.nio.file.Files.readAllBytes(original.toPath());
        if(UltraHdr.hasHdrMetadata(raw)) throw new AlreadyHdr();
        raw=null;
        BitmapFactory.Options bounds=new BitmapFactory.Options(); bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(original.getPath(),bounds); checkSize(bounds);
        if(!"image/jpeg".equals(bounds.outMimeType)) throw new IOException("Only JPEG is supported");
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
        opts.inPreferredColorSpace=ColorSpace.get(ColorSpace.Named.SRGB);
        opts.inMutable=true;
        Bitmap bitmap=BitmapFactory.decodeFile(original.getPath(),opts);
        if(bitmap==null) throw new IOException("Cannot decode JPEG");
        Bitmap small=null,map=null;
        try {
            if(bitmap.hasGainmap()) throw new AlreadyHdr();
            int w=bitmap.getWidth(),h=bitmap.getHeight();
            if(auto) correct(bitmap);
            try(FileOutputStream out=new FileOutputStream(work)){
                if(!bitmap.compress(Bitmap.CompressFormat.JPEG,96,out)) throw new IOException("JPEG compression failed");
                out.getFD().sync();
            }
            preserveExif(original,work);
            small=Bitmap.createScaledBitmap(bitmap,Math.max(1,w/2),Math.max(1,h/2),true);
            int gw=small.getWidth(),gh=small.getHeight();
            // Highlight-selective, spatially varying gain; no fabricated scene detail.
            map=Bitmap.createBitmap(gw,gh,Bitmap.Config.ARGB_8888);
            int[] row=new int[gw];
            for(int y=0;y<gh;y++){
                small.getPixels(row,0,gw,0,y,gw,1);
                for(int x=0;x<gw;x++){
                    int c=row[x]; double l=luma(c)/255.0;
                    double p=Math.pow(clamp((l-.62)/.38),1.47);
                    int v=(int)Math.round(p*255);
                    row[x]=0xff000000|(v<<16)|(v<<8)|v;
                }
                map.setPixels(row,0,gw,0,y,gw,1);
            }
            ByteArrayOutputStream gain=new ByteArrayOutputStream();
            if(!map.compress(Bitmap.CompressFormat.JPEG,95,gain)) throw new IOException("Gain-map encoding failed");
            byte[] out=UltraHdr.encode(java.nio.file.Files.readAllBytes(work.toPath()),gain.toByteArray(),stops);
            int[] lengths=UltraHdr.validate(out);
            BitmapFactory.Options a=new BitmapFactory.Options(); a.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(out,0,lengths[0],a);
            BitmapFactory.Options g=new BitmapFactory.Options();g.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(out,lengths[0],lengths[1],g);
            if(a.outWidth!=w||a.outHeight!=h||g.outWidth!=gw||g.outHeight!=gh)
                throw new IOException("HDR dimension verification failed");
            // Release working pixel buffers before the final full-resolution decode.
            map.recycle();map=null;
            if(small!=bitmap){small.recycle();small=null;} else small=null;
            bitmap.recycle();
            // Decode the final artifact through Android's HDR-capable decoder too.
            Bitmap decoded=BitmapFactory.decodeByteArray(out,0,out.length);
            if(decoded==null) throw new IOException("Android could not decode the generated JPEG");
            try { if(!decoded.hasGainmap()) throw new IOException("Android did not recognise the generated gain map; original unchanged"); }
            finally { decoded.recycle(); }
            return out;
        } finally {
            if(map!=null)map.recycle();
            if(small!=null&&small!=bitmap)small.recycle();
            if(!bitmap.isRecycled())bitmap.recycle();
        }
    }
    private static double clamp(double v){return Math.max(0,Math.min(1,v));}
    private static double luma(int c){return .2126*((c>>>16)&255)+.7152*((c>>>8)&255)+.0722*(c&255);}
    private static void correct(Bitmap b){
        int w=b.getWidth(),h=b.getHeight(); int[] row=new int[w]; int[] hist=new int[256];
        long n=0;double sum=0;
        int step=Math.max(1,Math.min(w,h)/180);
        for(int y=0;y<h;y+=step){
            b.getPixels(row,0,w,0,y,w,1);
            for(int x=0;x<w;x+=step){int l=(int)luma(row[x]);hist[l]++;sum+=l;n++;}
        }
        int p5=0;long count=0;for(;p5<255;p5++){count+=hist[p5];if(count>=n*.05)break;}
        double mean=sum/n;
        // Apply a conservative tone correction only to bright/raised-black SDR.
        double amount=clamp((mean-142)/55)*clamp((p5-18)/48);
        if(amount<.12)return;
        double black=Math.min(.17,(p5/255.0)*.55)*amount;
        int[] lut=new int[256];
        for(int i=0;i<256;i++){
            double q=clamp((i/255.0-black)/(1-black));
            q=Math.pow(q,1+.21*amount);
            q=clamp(q+(q-.5)*q*(1-q)*.60*amount);
            lut[i]=(int)Math.round(q*255);
        }
        for(int y=0;y<h;y++){
            b.getPixels(row,0,w,0,y,w,1);
            for(int x=0;x<w;x++){int c=row[x];row[x]=0xff000000|(lut[(c>>>16)&255]<<16)|(lut[(c>>>8)&255]<<8)|lut[c&255];}
            b.setPixels(row,0,w,0,y,w,1);
        }
    }
    private static void preserveExif(File original, File output) throws IOException {
        ExifInterface a=new ExifInterface(original.getPath()),b=new ExifInterface(output.getPath());
        String[] tags={"Orientation","DateTime","DateTimeOriginal","DateTimeDigitized","OffsetTime","OffsetTimeOriginal","OffsetTimeDigitized","SubSecTime","SubSecTimeOriginal","SubSecTimeDigitized","Make","Model","LensMake","LensModel","FNumber","ExposureTime","PhotographicSensitivity","ISOSpeedRatings","FocalLength","FocalLengthIn35mmFilm","ExposureBiasValue","WhiteBalance","Flash","GPSLatitude","GPSLatitudeRef","GPSLongitude","GPSLongitudeRef","GPSAltitude","GPSAltitudeRef","GPSDateStamp","GPSTimeStamp","GPSProcessingMethod"};
        for(String tag:tags){String v=a.getAttribute(tag);if(v!=null)b.setAttribute(tag,v);}
        b.saveAttributes();
    }
}
