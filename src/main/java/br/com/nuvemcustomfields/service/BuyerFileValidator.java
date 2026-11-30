package br.com.nuvemcustomfields.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.springframework.stereotype.Component;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

@Component
public class BuyerFileValidator {
    private final java.util.concurrent.Semaphore processing=new java.util.concurrent.Semaphore(1);
    public record Validated(String name, String type, String format) {}
    public Validated validate(byte[] bytes, String name, Set<String> allowed) {
        if(!processing.tryAcquire()) throw new BuyerUploadLedger.Rejected("upload.rate.limit");
        try { return validateContent(bytes,name,allowed); }
        finally { processing.release(); }
    }
    private Validated validateContent(byte[] bytes, String name, Set<String> allowed) {
        if (bytes.length==0 || bytes.length>BuyerUploadPolicy.MAX_FILE_BYTES) throw new BuyerUploadLedger.Rejected("upload.size.invalid");
        String safe=(name==null ? "arquivo" : name).replace('\\','/');
        safe=safe.substring(safe.lastIndexOf('/')+1).replaceAll("[^\\p{L}\\p{N}._ ()-]","_");
        if (safe.isBlank()) safe="arquivo";
        if (safe.length()>180) safe=safe.substring(safe.length()-180);
        try {
            String format;
            if (bytes.length>8 && new String(bytes,0,5,StandardCharsets.US_ASCII).equals("%PDF-")) {
                if (!new String(bytes,Math.max(0,bytes.length-1024),Math.min(1024,bytes.length),StandardCharsets.ISO_8859_1).contains("%%EOF"))
                    throw new IllegalArgumentException();
                try (var pdf=Loader.loadPDF(bytes)) {
                    if (pdf.isEncrypted() || pdf.getNumberOfPages()<1 || pdf.getNumberOfPages()>500) throw new IllegalArgumentException();
                    // Do not release embedded executables, scripts, actions or attachments.
                    var pending=new java.util.ArrayDeque<org.apache.pdfbox.cos.COSBase>();
                    var seen=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<org.apache.pdfbox.cos.COSBase,Boolean>());
                    pending.add(pdf.getDocumentCatalog().getCOSObject());
                    while(!pending.isEmpty()) {
                        var object=pending.removeFirst();
                        if(!seen.add(object)) continue;
                        if(seen.size()>100_000) throw new IllegalArgumentException();
                        if(object instanceof org.apache.pdfbox.cos.COSObject indirect) {
                            if(indirect.getObject()!=null) pending.add(indirect.getObject());
                        } else if(object instanceof org.apache.pdfbox.cos.COSArray array) {
                            for(var value:array) if(value!=null) pending.add(value);
                        } else if (object instanceof COSDictionary dictionary) {
                            for (String key: new String[]{"JS","JavaScript","OpenAction","AA","EmbeddedFiles","EF","Launch","RichMedia","XFA"})
                                if (dictionary.containsKey(COSName.getPDFName(key))) throw new IllegalArgumentException();
                            String action=dictionary.getNameAsString(COSName.S);
                            if (Set.of("JavaScript","Launch","SubmitForm","ImportData","GoToR").contains(action==null?"":action)) throw new IllegalArgumentException();
                            for(var value:dictionary.getValues()) if(value!=null) pending.add(value);
                        }
                    }
                    for (var page:pdf.getPages()) if (!page.getAnnotations().isEmpty()) throw new IllegalArgumentException();
                }
                format="PDF";
            } else if (isWebp(bytes)) {
                format="WEBP";
            } else if (isHeic(bytes)) {
                format="HEIC";
            } else if (safe.toLowerCase(java.util.Locale.ROOT).endsWith(".svg")) {
                validateSvg(bytes);
                format="SVG";
            } else {
                try (var stream=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                    var readers=ImageIO.getImageReaders(stream);
                    if (!readers.hasNext()) throw new IllegalArgumentException();
                    var reader=readers.next();
                    try {
                        reader.setInput(stream,true,true);
                        format=reader.getFormatName().toUpperCase(java.util.Locale.ROOT);
                        if (format.equals("JPG")) format="JPEG";
                        if (!Set.of("JPEG","PNG").contains(format)) throw new IllegalArgumentException();
                        int width=reader.getWidth(0),height=reader.getHeight(0);
                        if (width<=0 || height<=0 || (long)width*height>40_000_000) throw new IllegalArgumentException();
                        var image=reader.read(0);
                        if(image==null) throw new IllegalArgumentException();
                        image.flush();
                    } finally {reader.dispose();}
                }
                // Reject missing terminal markers rather than accepting a partial decode.
                if (format.equals("JPEG") && (bytes[bytes.length-2]!=(byte)0xff || bytes[bytes.length-1]!=(byte)0xd9)) throw new IllegalArgumentException();
                if (format.equals("PNG") && (bytes.length<12 || !new String(bytes,bytes.length-8,4,StandardCharsets.US_ASCII).equals("IEND"))) throw new IllegalArgumentException();
            }
            String extension=safe.contains(".") ? safe.substring(safe.lastIndexOf('.')+1).toUpperCase(java.util.Locale.ROOT) : "";
            if (!allowed.contains(format) || !(extension.equals(format)
                    || (format.equals("JPEG") && extension.equals("JPG"))
                    || (format.equals("HEIC") && extension.equals("HEIF")))) throw new IllegalArgumentException();
            String type=switch(format) { case "PDF" -> "application/pdf"; case "PNG" -> "image/png";
                case "WEBP" -> "image/webp"; case "HEIC" -> "image/heic"; case "SVG" -> "image/svg+xml"; default -> "image/jpeg"; };
            return new Validated(safe,type,format);
        } catch(Exception e) { throw new BuyerUploadLedger.Rejected("upload.content.invalid"); }
    }
    private static boolean isWebp(byte[] b) {
        if (b.length < 25 || !ascii(b,0,4).equals("RIFF") || !ascii(b,8,4).equals("WEBP")) return false;
        long size=Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(b,4,4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt());
        if(size+8!=b.length) return false;
        boolean image=false;
        for(int i=12;i<b.length;) {
            if(i+8>b.length) return false;
            String chunk=ascii(b,i,4);
            long length=Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(b,i+4,4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt());
            long next=(long)i+8+length+(length&1);
            if(next>b.length) return false;
            if(chunk.equals("VP8L")) image=length>=5 && b[i+8]==0x2f;
            if(chunk.equals("VP8 ")) image=length>=10 && b[i+11]==(byte)0x9d && b[i+12]==0x01 && b[i+13]==0x2a;
            if(chunk.equals("ANMF")) image=length>=16;
            i=(int)next;
        }
        return image;
    }
    private static boolean isHeic(byte[] b) {
        if(b.length<40 || !ascii(b,4,4).equals("ftyp")) return false;
        long size=Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(b,0,4).getInt());
        if(size<16 || size>b.length || size%4!=0) return false;
        var brands=Set.of("heic","heix","hevc","hevx","heim","heis","hevm","hevs","mif1","msf1");
        boolean brand=brands.contains(ascii(b,8,4));
        for(int i=16;i+4<=size;i+=4) brand |= brands.contains(ascii(b,i,4));
        if(!brand) return false;
        boolean meta=false,media=false;
        for(long pos=size;pos<b.length;) {
            if(pos+8>b.length) return false;
            int at=(int)pos;
            long box=Integer.toUnsignedLong(java.nio.ByteBuffer.wrap(b,at,4).getInt());
            String kind=ascii(b,at+4,4);
            int header=8;
            if(box==1) {
                if(pos+16>b.length) return false;
                box=java.nio.ByteBuffer.wrap(b,at+8,8).getLong();
                header=16;
            } else if(box==0) {
                box=b.length-pos;
            }
            if(box<header || box>b.length-pos) return false;
            if(kind.equals("meta") && box>=header+4) meta=true;
            if(kind.equals("mdat") && box>header) media=true;
            pos+=box;
        }
        return meta && media;
    }
    private static String ascii(byte[] b,int offset,int length) { return new String(b,offset,length,StandardCharsets.US_ASCII); }
    private static void validateSvg(byte[] bytes) throws Exception {
        var f=javax.xml.parsers.DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        f.setFeature("http://xml.org/sax/features/external-general-entities",false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        f.setXIncludeAware(false); f.setExpandEntityReferences(false);
        f.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD,"");
        f.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        var builder=f.newDocumentBuilder();
        builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
            @Override public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {throw e;}
            @Override public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {throw e;}
        });
        var doc=builder.parse(new ByteArrayInputStream(bytes));
        var root=doc.getDocumentElement();
        if(!"svg".equals(root.getLocalName()) || !"http://www.w3.org/2000/svg".equals(root.getNamespaceURI())) throw new IllegalArgumentException();
        var nodes=doc.getElementsByTagName("*");
        if(nodes.getLength()>100_000) throw new IllegalArgumentException();
        var elementsById=new java.util.HashMap<String,org.w3c.dom.Element>();
        var useTargets=new java.util.ArrayList<String>();
        for(int i=0;i<nodes.getLength();i++) {
            var node=(org.w3c.dom.Element)nodes.item(i);
            if(!"http://www.w3.org/2000/svg".equals(node.getNamespaceURI())) throw new IllegalArgumentException();
            var tag=node.getLocalName().toLowerCase(java.util.Locale.ROOT);
            if(Set.of("script","foreignobject","style","animate","animatetransform","animatemotion","set","handler","listener").contains(tag)) throw new IllegalArgumentException();
            String id=node.getAttribute("id");
            if(id!=null && !id.isBlank()) elementsById.put(id,node);
            var attrs=node.getAttributes();
            for(int j=0;j<attrs.getLength();j++) {
                var attr=attrs.item(j); String key=attr.getLocalName().toLowerCase(java.util.Locale.ROOT);
                String value=attr.getNodeValue().strip().toLowerCase(java.util.Locale.ROOT);
                String compact=value.replaceAll("\\s+", "");
                if(("base".equals(key) && javax.xml.XMLConstants.XML_NS_URI.equals(attr.getNamespaceURI()))
                        || key.startsWith("on") || key.equals("style") || compact.contains("javascript:") || compact.contains("data:") || compact.contains("url(") || value.contains("\\")) throw new IllegalArgumentException();
                if(key.equals("href")) {
                    if(!value.matches("#[a-z0-9_.:-]+")) throw new IllegalArgumentException();
                    if("use".equals(tag)) useTargets.add(attr.getNodeValue().strip().substring(1));
                }
            }
        }
        if(useTargets.size()>32) throw new IllegalArgumentException();
        for(String targetId:useTargets) {
            var target=elementsById.get(targetId);
            if(target!=null) {
                if("use".equalsIgnoreCase(target.getLocalName()) || target.getElementsByTagNameNS("http://www.w3.org/2000/svg","use").getLength()>0)
                    throw new IllegalArgumentException();
            }
        }
        var walk=new java.util.ArrayDeque<org.w3c.dom.Node>();
        walk.add(doc);
        while(!walk.isEmpty()) {
            var current=walk.removeFirst();
            if(current.getNodeType()==org.w3c.dom.Node.PROCESSING_INSTRUCTION_NODE) throw new IllegalArgumentException();
            for(var child=current.getFirstChild();child!=null;child=child.getNextSibling()) walk.add(child);
        }
    }

}
