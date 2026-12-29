package dev.saiteja.xdr;
import java.nio.file.*;
import java.io.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.util.Arrays;

public class CodecTest {
    static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
    static byte[] jpeg(int w,int h,int type)throws Exception{
        BufferedImage im=new BufferedImage(w,h,type);
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){int v=(x+y)*255/(w+h-2);im.setRGB(x,y,0xff000000|v*0x10101);}
        ByteArrayOutputStream out=new ByteArrayOutputStream();check(ImageIO.write(im,"JPEG",out),"JPEG encode");return out.toByteArray();
    }
    static void verify(byte[] base,byte[] gain,byte[] out)throws Exception{
        int[] n=UltraHdr.validate(out);
        check(n[0]+n[1]==out.length,"lengths");
        check(UltraHdr.hasHdrMetadata(out),"HDR recognition");
        BufferedImage a=ImageIO.read(new ByteArrayInputStream(base)),b=ImageIO.read(new ByteArrayInputStream(out,0,n[0]));
        BufferedImage c=ImageIO.read(new ByteArrayInputStream(gain)),d=ImageIO.read(new ByteArrayInputStream(out,n[0],n[1]));
        check(a.getWidth()==b.getWidth()&&a.getHeight()==b.getHeight(),"primary dimensions");
        check(c.getWidth()==d.getWidth()&&c.getHeight()==d.getHeight(),"gain dimensions");
        check(a.getRGB(0,0)==b.getRGB(0,0)&&a.getRGB(a.getWidth()/2,a.getHeight()/2)==b.getRGB(b.getWidth()/2,b.getHeight()/2),"base unchanged by packaging");
        check(c.getRGB(c.getWidth()/2,c.getHeight()/2)==d.getRGB(d.getWidth()/2,d.getHeight()/2),"gain unchanged by packaging");
        try{UltraHdr.validate(Arrays.copyOf(out,out.length-1));throw new AssertionError("truncated file accepted");}catch(IOException expected){}
        System.out.println("PASS: primary "+a.getWidth()+"x"+a.getHeight()+", gain "+c.getWidth()+"x"+c.getHeight()+", "+out.length+" bytes");
    }
    static void verifyExif(byte[] base,byte[] gain)throws Exception{
        byte[] exif=UltraHdr.segment(0xe1,UltraHdr.join(UltraHdr.ascii("Exif\0\0"),
                new byte[]{'I','I',42,0,8,0,0,0,0,0,0,0,0,0}));
        byte[] source=UltraHdr.inject(base,UltraHdr.xmp("old XMP"),exif);
        byte[] output=UltraHdr.encode(base,gain,1.5,UltraHdr.originalExif(source));
        check(Arrays.equals(exif,UltraHdr.originalExif(output)),"original EXIF bytes retained");
        check(!new String(output,java.nio.charset.StandardCharsets.ISO_8859_1).contains("old XMP"),"old XMP excluded");
        verify(base,gain,output);
        check(UltraHdr.originalExif(base).length==0,"no EXIF");
        try{UltraHdr.originalExif(UltraHdr.inject(base,exif,exif));throw new AssertionError("duplicate EXIF");}
        catch(IOException expected){}
        try{UltraHdr.originalExif(new byte[]{-1,-40,-1,-31,0,30});throw new AssertionError("truncated EXIF");}
        catch(IOException expected){}
    }
    public static void main(String[] args)throws Exception{
        byte[] a=jpeg(120,160,BufferedImage.TYPE_INT_RGB),b=jpeg(60,80,BufferedImage.TYPE_BYTE_GRAY);
        check(!UltraHdr.hasHdrMetadata(a),"SDR detection");
        verifyExif(a,b);
        verify(a,b,UltraHdr.encode(a,b,1.5));
        verify(a,jpeg(60,80,BufferedImage.TYPE_INT_RGB),UltraHdr.encode(a,jpeg(60,80,BufferedImage.TYPE_INT_RGB),1.5));
        try{UltraHdr.encode(a,b,7);throw new AssertionError("invalid strength accepted");}catch(IOException expected){}
        if(args.length==3){a=Files.readAllBytes(Path.of(args[0]));b=Files.readAllBytes(Path.of(args[1]));byte[] h=UltraHdr.encode(a,b,1.5);verify(a,b,h);Files.write(Path.of(args[2]),h);}
        System.out.println("All codec checks passed.");
    }
}
