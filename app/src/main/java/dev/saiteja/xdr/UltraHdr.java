package dev.saiteja.xdr;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** JPEG/R encoder matching the Adobe gain-map + Google container + MPF layout
 * tested on the Reno15.  No Android dependencies, so it is JVM-testable. */
public final class UltraHdr {
    private static final byte[] XMP = ascii("http://ns.adobe.com/xap/1.0/\0");
    private static final byte[] MPF = ascii("MPF\0");
    private static final byte[] EXIF = ascii("Exif\0\0");
    private UltraHdr() {}
    static byte[] ascii(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static byte[] join(byte[]... parts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p);
        return out.toByteArray();
    }
    static boolean starts(byte[] a, int at, byte[] b) {
        if (at < 0 || at + b.length > a.length) return false;
        for (int i=0;i<b.length;i++) if(a[at+i]!=b[i]) return false;
        return true;
    }
    static int u16(byte[] b, int i) { return ((b[i]&255)<<8)|(b[i+1]&255); }
    static boolean standalone(byte[] b) { return b.length>=4 && u16(b,0)==0xffd8 && u16(b,b.length-2)==0xffd9; }
    static byte[] segment(int marker, byte[] data) throws IOException {
        if(data.length>65533) throw new IOException("JPEG segment is too large");
        ByteBuffer h=ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN);
        h.put((byte)0xff).put((byte)marker).putShort((short)(data.length+2));
        return join(h.array(),data);
    }
    static byte[] inject(byte[] jpeg, byte[]... blocks) throws IOException {
        if(!standalone(jpeg)) throw new IOException("Invalid standalone JPEG");
        int p=2;
        if(jpeg.length>6 && u16(jpeg,2)==0xffe0) p+=2+u16(jpeg,4);
        if(p>jpeg.length-2) throw new IOException("Invalid JPEG header");
        return join(Arrays.copyOfRange(jpeg,0,p),join(blocks),Arrays.copyOfRange(jpeg,p,jpeg.length));
    }
    // Keep TIFF offsets, unknown camera tags and MakerNotes intact. Only the
    // EXIF APP1 segment travels with the new pixels. XMP and MPF are rebuilt.
    static byte[] originalExif(byte[] jpeg) throws IOException {
        if(jpeg.length<2 || u16(jpeg,0)!=0xffd8)throw new IOException("Invalid JPEG header");
        byte[] exif=null;
        int pos=2;
        while(pos<jpeg.length){
            if((jpeg[pos]&255)!=0xff)throw new IOException("Invalid JPEG marker");
            while(pos<jpeg.length && (jpeg[pos]&255)==0xff)pos++;
            if(pos==jpeg.length)throw new IOException("Incomplete JPEG marker");
            int marker=jpeg[pos++]&255;
            if(marker==0xda || marker==0xd9)break;
            if(marker==0x01 || (marker>=0xd0 && marker<=0xd7))continue;
            if(pos+2>jpeg.length)throw new IOException("Incomplete JPEG header");
            int length=u16(jpeg,pos);
            if(length<2 || length>jpeg.length-pos)throw new IOException("Invalid JPEG segment length");
            if(marker==0xe1 && length>=2+EXIF.length && starts(jpeg,pos+2,EXIF)){
                if(exif!=null)throw new IOException("Multiple EXIF blocks in original JPEG");
                exif=Arrays.copyOfRange(jpeg,pos-2,pos+length);
            }
            pos+=length;
        }
        return exif==null?new byte[0]:exif;
    }
    static byte[] xmp(String xml) throws IOException { return segment(0xe1,join(XMP,ascii(xml))); }
    static byte[] mpf(int primary, int gain, int offset) throws IOException {
        ByteBuffer t=ByteBuffer.allocate(82).order(ByteOrder.BIG_ENDIAN);
        t.putShort((short)0x4d4d).putShort((short)42).putInt(8).putShort((short)3);
        t.putShort((short)0xb000).putShort((short)7).putInt(4).put(ascii("0100"));
        t.putShort((short)0xb001).putShort((short)4).putInt(1).putInt(2);
        t.putShort((short)0xb002).putShort((short)7).putInt(32).putInt(50);
        t.putInt(0);
        t.putInt(0x030000).putInt(primary).putInt(0).putShort((short)0).putShort((short)0);
        t.putInt(0).putInt(gain).putInt(offset).putShort((short)0).putShort((short)0);
        return segment(0xe2,join(MPF,t.array()));
    }
    private static final String OPEN="<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">";
    private static final String CLOSE="</rdf:RDF></x:xmpmeta>";
    public static byte[] encode(byte[] base,byte[] map,double stops) throws IOException {
        return encode(base,map,stops,new byte[0]);
    }
    static byte[] encode(byte[] base,byte[] map,double stops,byte[] exif) throws IOException {
        if(!Double.isFinite(stops)||stops<0.25||stops>3) throw new IOException("Invalid HDR strength");
        if(exif.length>0 && originalExif(base).length>0)throw new IOException("Duplicate EXIF metadata");
        String s=String.format(java.util.Locale.ROOT,"%.3f",stops);
        byte[] gain=inject(map,xmp(OPEN+"<rdf:Description xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0/\" hdrgm:Version=\"1.0\" hdrgm:GainMapMin=\"0\" hdrgm:GainMapMax=\""+s+"\" hdrgm:Gamma=\"1\" hdrgm:OffsetSDR=\"0\" hdrgm:OffsetHDR=\"0\" hdrgm:HDRCapacityMin=\"0\" hdrgm:HDRCapacityMax=\""+s+"\" hdrgm:BaseRenditionIsHDR=\"False\"/>"+CLOSE));
        byte[] meta=xmp(OPEN+"<rdf:Description xmlns:Container=\"http://ns.google.com/photos/1.0/container/\" xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\" xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0/\" hdrgm:Version=\"1.0\"><Container:Directory><rdf:Seq><rdf:li rdf:parseType=\"Resource\"><Container:Item Item:Semantic=\"Primary\" Item:Mime=\"image/jpeg\"/></rdf:li><rdf:li rdf:parseType=\"Resource\"><Container:Item Item:Semantic=\"GainMap\" Item:Mime=\"image/jpeg\" Item:Length=\""+gain.length+"\"/></rdf:li></rdf:Seq></Container:Directory></rdf:Description>"+CLOSE);
        byte[] probe=inject(base,exif,meta,mpf(0,0,0));
        int marker=findMpf(probe);
        if(marker<0) throw new IOException("MPF header not found");
        byte[] out=join(inject(base,exif,meta,mpf(probe.length,gain.length,probe.length-marker)),gain);
        validate(out); return out;
    }
    // TIFF header begins immediately after MPF signature.
    static int findMpf(byte[] jpeg) {
        int pos=2;
        while(pos+4<=jpeg.length && (jpeg[pos]&255)==255) {
            int m=jpeg[pos+1]&255; if(m==0xda||m==0xd9) break;
            int len=u16(jpeg,pos+2);
            if(len<2||pos+2+len>jpeg.length) break;
            if(m==0xe2 && starts(jpeg,pos+4,MPF)) return pos+8;
            pos+=2+len;
        }
        return -1;
    }
    /** Conservative: existing Adobe, ISO or Google gain-map metadata means skip. */
    public static boolean hasHdrMetadata(byte[] jpeg) {
        int pos=2;
        while(pos+4<=jpeg.length && (jpeg[pos]&255)==255) {
            int m=jpeg[pos+1]&255; if(m==0xda||m==0xd9) break;
            int len=u16(jpeg,pos+2); if(len<2||pos+2+len>jpeg.length) break;
            if(m==0xe1||m==0xe2) {
                String header=new String(jpeg,pos+4,len-2,StandardCharsets.ISO_8859_1);
                if(header.contains("hdr-gain-map")||header.contains("GainMap")||header.contains("21496")) return true;
            }
            pos+=2+len;
        }
        return false;
    }
    /** Validate the exact layout generated by encode, including MPF bounds and both JPEG delimiters. */
    public static int[] validate(byte[] bytes) throws IOException {
        if(bytes.length<128||u16(bytes,0)!=0xffd8||!hasHdrMetadata(bytes)) throw new IOException("HDR metadata missing");
        int t=findMpf(bytes);
        if(t<0||t+82>bytes.length) throw new IOException("MPF missing");
        ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        int n=b.getInt(t+54), secondarySize=b.getInt(t+70), off=b.getInt(t+74);
        long start=(long)t+off;
        if(n<4||secondarySize<4||start!=n||start+secondarySize!=bytes.length||
            u16(bytes,n-2)!=0xffd9||u16(bytes,n)!=0xffd8||u16(bytes,bytes.length-2)!=0xffd9)
            throw new IOException("Invalid MPF offsets or JPEG boundaries");
        return new int[]{n,secondarySize};
    }
}
