package br.com.nuvemcustomfields.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.springframework.stereotype.Component;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

@Component
public class BuyerFileValidator {
    static final long MAX_IMAGE_PIXELS = 40_000_000;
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
                        if (width<=0 || height<=0 || (long)width*height>MAX_IMAGE_PIXELS) throw new IllegalArgumentException();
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
    private static boolean isWebp(byte[] bytes) {
        return bytes.length >= 20 && ascii(bytes, 0, 4).equals("RIFF")
                && ascii(bytes, 8, 4).equals("WEBP")
                && littleEndian(bytes, 4, 4) == bytes.length - 8
                && webpImage(bytes, 12, bytes.length, true);
    }

    private static boolean webpImage(byte[] bytes, int start, int end, boolean outer) {
        boolean still = false;
        boolean animation = false;
        boolean animationHeader = false;
        boolean frame = false;
        long canvasWidth = 0;
        long canvasHeight = 0;
        for (int chunk = start; chunk < end;) {
            if (end - chunk < 8) return false;
            int data = chunk + 8;
            long length = littleEndian(bytes, chunk + 4, 4);
            long paddedLength = length + (length & 1);
            if (paddedLength > end - data) return false;
            switch (ascii(bytes, chunk, 4)) {
                case "VP8X" -> {
                    if (!outer || chunk != start || length != 10) return false;
                    animation = (bytes[data] & 2) != 0;
                    canvasWidth = littleEndian(bytes, data + 4, 3) + 1;
                    canvasHeight = littleEndian(bytes, data + 7, 3) + 1;
                }
                case "VP8L" -> {
                    if (still || animation || length <= 5 || bytes[data] != 0x2f
                            || (bytes[data + 4] & 0xe0) != 0) return false;
                    still = true;
                }
                case "VP8 " -> {
                    if (still || animation || length <= 10 || (bytes[data] & 1) != 0
                            || bytes[data + 3] != (byte) 0x9d || bytes[data + 4] != 1 || bytes[data + 5] != 0x2a
                            || (littleEndian(bytes, data + 6, 2) & 0x3fff) == 0
                            || (littleEndian(bytes, data + 8, 2) & 0x3fff) == 0) return false;
                    long partitionSize = littleEndian(bytes, data, 3) >>> 5;
                    if (partitionSize == 0 || partitionSize > length - 10) return false;
                    still = true;
                }
                case "ANIM" -> {
                    if (!outer || !animation || animationHeader || length != 6) return false;
                    animationHeader = true;
                }
                case "ANMF" -> {
                    if (!outer || !animationHeader || length <= 16
                            || !webpFrameFits(bytes, data, canvasWidth, canvasHeight)
                            || !webpImage(bytes, data + 16, data + (int) length, false)) return false;
                    frame = true;
                }
                default -> { }
            }
            chunk = data + (int) paddedLength;
        }
        return animation ? frame : still;
    }

    private static boolean webpFrameFits(byte[] bytes, int start, long canvasWidth, long canvasHeight) {
        long x = 2 * littleEndian(bytes, start, 3);
        long y = 2 * littleEndian(bytes, start + 3, 3);
        long width = littleEndian(bytes, start + 6, 3) + 1;
        long height = littleEndian(bytes, start + 9, 3) + 1;
        return x + width <= canvasWidth && y + height <= canvasHeight;
    }

    private static long littleEndian(byte[] bytes, int start, int size) {
        long value = 0;
        for (int i = size - 1; i >= 0; i--) value = (value << 8) | Byte.toUnsignedInt(bytes[start + i]);
        return value;
    }

    private record Box(String type, int data, int end) {
        int length() { return end - data; }
    }

    private static Box readBox(byte[] bytes, int start, int end) {
        if (end - start < 8) throw new IllegalArgumentException();
        var header = ByteBuffer.wrap(bytes, start, end - start);
        long size = Integer.toUnsignedLong(header.getInt());
        String kind = ascii(bytes, start + 4, 4);
        header.getInt();
        if (size == 1) size = header.getLong();
        else if (size == 0) size = end - start;
        int headerSize = header.position() - start;
        if (size < headerSize || size > end - start) throw new IllegalArgumentException();
        return new Box(kind, start + headerSize, start + (int) size);
    }

    private static Map<String, Box> boxes(byte[] bytes, int start, int end) {
        Map<String, Box> result = new HashMap<>();
        int count = 0;
        for (int offset = start; offset < end;) {
            if (++count > 4096) throw new IllegalArgumentException();
            Box box = readBox(bytes, offset, end);
            result.putIfAbsent(box.type(), box);
            offset = box.end();
        }
        return result;
    }

    private static boolean isHeic(byte[] bytes) {
        if (bytes.length < 40 || !ascii(bytes, 4, 4).equals("ftyp")) return false;
        Box type = readBox(bytes, 0, bytes.length);
        if (type.length() < 8 || type.length() % 4 != 0) return false;
        var brands = Set.of("heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", "mif1", "msf1");
        boolean compatible = brands.contains(ascii(bytes, type.data(), 4));
        for (int i = type.data() + 8; i < type.end(); i += 4) compatible |= brands.contains(ascii(bytes, i, 4));
        if (!compatible) return false;

        var top = boxes(bytes, type.end(), bytes.length);
        Box meta = top.get("meta");
        if (meta == null || meta.length() < 4) return false;
        var metadata = boxes(bytes, meta.data() + 4, meta.end());
        Box handler = metadata.get("hdlr");
        Box primary = metadata.get("pitm");
        Box items = metadata.get("iinf");
        Box locations = metadata.get("iloc");
        Box properties = metadata.get("iprp");
        if (handler == null || handler.length() < 12 || !ascii(bytes, handler.data() + 8, 4).equals("pict")
                || primary == null || primary.length() < 6 || items == null || locations == null || properties == null)
            return false;
        var identifier = payload(bytes, primary);
        int primaryVersion = identifier.getInt() >>> 24;
        if (primaryVersion > 1) return false;
        long itemId = readUnsigned(identifier, primaryVersion == 0 ? 2 : 4);

        var propertyBoxes = boxes(bytes, properties.data(), properties.end());
        Box definitions = propertyBoxes.get("ipco");
        Box associations = propertyBoxes.get("ipma");
        if (definitions == null || associations == null || associations.length() < 8) return false;
        String imageType = primaryImageType(bytes, items, itemId);
        return itemId > 0 && Set.of("hvc1", "hev1", "grid", "iovl", "iden").contains(imageType)
                && hasPrimaryImageProperties(bytes, definitions, associations, itemId, imageType)
                && hasPrimaryImageData(payload(bytes, locations), itemId, top.get("mdat"), metadata.get("idat"));
    }

    private static boolean hasPrimaryImageProperties(byte[] bytes, Box definitions, Box associations,
                                                     long itemId, String imageType) {
        var properties = new ArrayList<Box>();
        for (int offset = definitions.data(); offset < definitions.end();) {
            if (properties.size() == 4096) return false;
            Box property = readBox(bytes, offset, definitions.end());
            properties.add(property);
            offset = property.end();
        }
        var entries = payload(bytes, associations);
        int versionAndFlags = entries.getInt();
        int version = versionAndFlags >>> 24;
        if (version > 1) return false;
        boolean wideIndex = (versionAndFlags & 1) != 0;
        long entryCount = readUnsigned(entries, 4);
        boolean dimensions = false;
        boolean codec = false;
        for (long entry = 0; entry < entryCount; entry++) {
            long associatedItem = readUnsigned(entries, version == 0 ? 2 : 4);
            int associationCount = Byte.toUnsignedInt(entries.get());
            for (int association = 0; association < associationCount; association++) {
                int index = (int) readUnsigned(entries, wideIndex ? 2 : 1) & (wideIndex ? 0x7fff : 0x7f);
                if (associatedItem != itemId || index == 0) continue;
                if (index > properties.size()) return false;
                Box property = properties.get(index - 1);
                if (property.type().equals("ispe")) {
                    if (dimensions || property.length() < 12) return false;
                    var extent = payload(bytes, property);
                    extent.getInt();
                    dimensions = extent.getInt() > 0 && extent.getInt() > 0;
                    if (!dimensions) return false;
                } else if (property.type().equals("hvcC")) {
                    if (codec || property.length() <= 23 || bytes[property.data()] != 1) return false;
                    codec = true;
                }
            }
        }
        boolean codedImage = imageType.equals("hvc1") || imageType.equals("hev1");
        // Derived items describe their layout separately and use the codec of their source items.
        return dimensions && (codedImage ? codec : !codec);
    }

    private static String primaryImageType(byte[] bytes, Box items, long itemId) {
        var contents = payload(bytes, items);
        int version = contents.getInt() >>> 24;
        if (version > 1) return "";
        long count = readUnsigned(contents, version == 0 ? 2 : 4);
        for (long i = 0; i < count; i++) {
            Box entry = readBox(bytes, items.data() + contents.position(), items.end());
            contents.position(entry.end() - items.data());
            if (!entry.type().equals("infe") || entry.length() < 12) continue;
            var info = payload(bytes, entry);
            int entryVersion = info.getInt() >>> 24;
            if (entryVersion != 2 && entryVersion != 3) continue;
            long id = readUnsigned(info, entryVersion == 2 ? 2 : 4);
            if (id == itemId) {
                info.getShort();
                if (info.remaining() < 4) return "";
                String kind = ascii(bytes, entry.data() + info.position(), 4);
                return kind;
            }
        }
        return "";
    }

    private static boolean hasPrimaryImageData(ByteBuffer location, long itemId, Box media, Box inline) {
        int version = location.getInt() >>> 24;
        if (version > 2) return false;
        int offsets = Byte.toUnsignedInt(location.get());
        int bases = Byte.toUnsignedInt(location.get());
        int indexSize = version == 0 ? 0 : bases & 15;
        int lengthSize = offsets & 15;
        int idSize = version < 2 ? 2 : 4;
        long count = readUnsigned(location, idSize);
        for (long i = 0; i < count; i++) {
            long id = readUnsigned(location, idSize);
            int method = version == 0 ? 0 : location.getShort() & 15;
            int reference = Short.toUnsignedInt(location.getShort());
            long base = readUnsigned(location, bases >>> 4);
            int extents = Short.toUnsignedInt(location.getShort());
            boolean valid = extents > 0 && reference == 0 && method <= 1;
            Box data = method == 0 ? media : inline;
            for (int extent = 0; extent < extents; extent++) {
                readUnsigned(location, indexSize);
                long offset = readUnsigned(location, offsets >>> 4);
                long length = readUnsigned(location, lengthSize);
                if (id != itemId) continue;
                long position = Math.addExact(base, offset);
                if (method == 1 && data != null) position = Math.addExact(data.data(), position);
                valid &= data != null && position >= data.data() && position < data.end()
                        && (lengthSize == 0 || length > 0 && length <= data.end() - position);
            }
            if (id == itemId) return valid;
        }
        return false;
    }

    private static ByteBuffer payload(byte[] bytes, Box box) {
        return ByteBuffer.wrap(bytes, box.data(), box.length()).slice();
    }

    private static long readUnsigned(ByteBuffer input, int size) {
        if (size > 8) throw new IllegalArgumentException();
        long value = 0;
        for (int i = 0; i < size; i++) value = (value << 8) | Byte.toUnsignedInt(input.get());
        if (value < 0) throw new IllegalArgumentException();
        return value;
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
