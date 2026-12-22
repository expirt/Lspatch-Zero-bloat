package org.lsposed.patch.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.zip.Adler32;

/**
 * Generates a minimal valid DEX ({@code dex\n035\0}) containing a single public subclass:
 * <pre>
 *   public class &lt;className&gt; extends &lt;superName&gt; {
 *       public &lt;className&gt;() { super(); }
 *   }
 * </pre>
 * Used for entry-hook / factory-shim mode when original outer DEX files are embedded inside
 * {@code origin.apk}: the manifest keeps the app's original {@code appComponentFactory} name while
 * this shim extends {@code LSPAppComponentFactoryStub}, avoiding manifest tampering indicators.
 */
public final class DexShimBuilder {

    private static final byte[] DEX_MAGIC = {'d', 'e', 'x', '\n', '0', '3', '5', 0};
    private static final int ENDIAN_TAG = 0x12345678;
    private static final int HEADER_SIZE = 0x70;
    private static final int NO_INDEX = -1;

    private static final int ACC_PUBLIC = 0x0001;
    private static final int ACC_CONSTRUCTOR = 0x10000;

    private static final int TYPE_HEADER = 0x0000;
    private static final int TYPE_STRING_ID = 0x0001;
    private static final int TYPE_TYPE_ID = 0x0002;
    private static final int TYPE_PROTO_ID = 0x0003;
    private static final int TYPE_METHOD_ID = 0x0005;
    private static final int TYPE_CLASS_DEF = 0x0006;
    private static final int TYPE_MAP_LIST = 0x1000;
    private static final int TYPE_CLASS_DATA = 0x2000;
    private static final int TYPE_CODE = 0x2001;
    private static final int TYPE_STRING_DATA = 0x2002;

    private static final class MethodId {
        final int classIdx;
        final int protoIdx;
        final int nameIdx;

        MethodId(int classIdx, int protoIdx, int nameIdx) {
            this.classIdx = classIdx;
            this.protoIdx = protoIdx;
            this.nameIdx = nameIdx;
        }
    }

    private DexShimBuilder() {
    }

    public static byte[] buildFactoryShim(String className, String superName) {
        if (className == null || className.isEmpty()) {
            throw new IllegalArgumentException("className is empty");
        }
        if (superName == null || superName.isEmpty()) {
            throw new IllegalArgumentException("superName is empty");
        }

        String classDesc = toDescriptor(className);
        String superDesc = toDescriptor(superName);
        if (classDesc.equals(superDesc)) {
            throw new IllegalArgumentException("className and superName resolve to the same type");
        }

        final String initName = "<init>";
        final String voidShorty = "V";

        List<String> strings = new ArrayList<>(new LinkedHashSet<>(Arrays.asList(classDesc, superDesc, initName, voidShorty)));
        Collections.sort(strings);

        List<String> types = new ArrayList<>(new LinkedHashSet<>(Arrays.asList(classDesc, superDesc, voidShorty)));
        types.sort(Comparator.comparingInt(strings::indexOf));

        int voidTypeIdx = types.indexOf(voidShorty);
        int initNameIdx = strings.indexOf(initName);
        int classTypeIdx = types.indexOf(classDesc);
        int superTypeIdx = types.indexOf(superDesc);

        List<MethodId> methods = new ArrayList<>();
        MethodId subInit = new MethodId(classTypeIdx, 0, initNameIdx);
        MethodId superInit = new MethodId(superTypeIdx, 0, initNameIdx);
        methods.add(subInit);
        methods.add(superInit);
        methods.sort(Comparator
                .comparingInt((MethodId m) -> m.classIdx)
                .thenComparingInt(m -> m.nameIdx)
                .thenComparingInt(m -> m.protoIdx));

        int subInitIdx = methods.indexOf(subInit);
        int superInitIdx = methods.indexOf(superInit);

        // Fixed-size table offsets
        int stringIdsOff = HEADER_SIZE;
        int typeIdsOff = stringIdsOff + strings.size() * 4;
        int protoIdsOff = typeIdsOff + types.size() * 4;
        int methodIdsOff = protoIdsOff + 12; // 1 proto_id_item: ()V
        int classDefsOff = methodIdsOff + methods.size() * 8;
        int dataStart = classDefsOff + 32; // 1 class_def_item

        // Build data section
        ByteArrayOutputStream data = new ByteArrayOutputStream();

        // 1. string_data_item[]
        int[] stringDataOffs = new int[strings.size()];
        for (int i = 0; i < strings.size(); i++) {
            stringDataOffs[i] = dataStart + data.size();
            writeBytes(data, buildStringData(strings.get(i)));
        }

        // 2. code_item (4-byte aligned)
        align4(data);
        int codeOff = dataStart + data.size();
        writeBytes(data, buildCodeItem(superInitIdx));

        // 3. class_data_item
        int classDataOff = dataStart + data.size();
        writeBytes(data, buildClassData(subInitIdx, 0 /* relative to codeOff */, codeOff));

        // 4. map_list (4-byte aligned)
        align4(data);
        int mapOff = dataStart + data.size();
        writeBytes(data, buildMapList(
                stringIdsOff, strings.size(),
                typeIdsOff, types.size(),
                protoIdsOff, 1,
                methodIdsOff, methods.size(),
                classDefsOff, 1,
                stringDataOffs[0], strings.size(),
                codeOff, 1,
                classDataOff, 1,
                mapOff
        ));

        int dataSize = data.size();
        int fileSize = dataStart + dataSize;

        ByteBuffer buf = ByteBuffer.allocate(fileSize).order(ByteOrder.LITTLE_ENDIAN);

        // Header (placeholder checksum & signature filled last)
        buf.put(DEX_MAGIC);
        buf.putInt(0);                  // checksum
        buf.put(new byte[20]);          // signature
        buf.putInt(fileSize);           // file_size
        buf.putInt(HEADER_SIZE);        // header_size
        buf.putInt(ENDIAN_TAG);         // endian_tag
        buf.putInt(0);                  // link_size
        buf.putInt(0);                  // link_off
        buf.putInt(mapOff);             // map_off
        buf.putInt(strings.size());     // string_ids_size
        buf.putInt(stringIdsOff);       // string_ids_off
        buf.putInt(types.size());       // type_ids_size
        buf.putInt(typeIdsOff);         // type_ids_off
        buf.putInt(1);                  // proto_ids_size
        buf.putInt(protoIdsOff);        // proto_ids_off
        buf.putInt(0);                  // field_ids_size
        buf.putInt(0);                  // field_ids_off
        buf.putInt(methods.size());     // method_ids_size
        buf.putInt(methodIdsOff);       // method_ids_off
        buf.putInt(1);                  // class_defs_size
        buf.putInt(classDefsOff);       // class_defs_off
        buf.putInt(dataSize);           // data_size
        buf.putInt(dataStart);          // data_off

        // string_ids
        for (int off : stringDataOffs) {
            buf.putInt(off);
        }

        // type_ids
        for (String t : types) {
            buf.putInt(strings.indexOf(t));
        }

        // proto_ids: ()V
        buf.putInt(strings.indexOf(voidShorty)); // shorty_idx
        buf.putInt(voidTypeIdx);                 // return_type_idx
        buf.putInt(0);                           // parameters_off

        // method_ids
        for (MethodId m : methods) {
            buf.putShort((short) m.classIdx);
            buf.putShort((short) m.protoIdx);
            buf.putInt(m.nameIdx);
        }

        // class_defs
        buf.putInt(classTypeIdx);       // class_idx
        buf.putInt(ACC_PUBLIC);         // access_flags
        buf.putInt(superTypeIdx);       // superclass_idx
        buf.putInt(0);                  // interfaces_off
        buf.putInt(NO_INDEX);           // source_file_idx
        buf.putInt(0);                  // annotations_off
        buf.putInt(classDataOff);       // class_data_off
        buf.putInt(0);                  // static_values_off

        // Data section
        buf.put(data.toByteArray());

        byte[] dex = buf.array();

        // Compute SHA-1 signature over bytes [32..end)
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(dex, 32, dex.length - 32);
            byte[] sha1 = md.digest();
            System.arraycopy(sha1, 0, dex, 12, 20);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }

        // Compute Adler32 checksum over bytes [12..end)
        Adler32 adler = new Adler32();
        adler.update(dex, 12, dex.length - 12);
        int checksum = (int) adler.getValue();
        ByteBuffer.wrap(dex, 8, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(checksum);

        return dex;
    }

    private static String toDescriptor(String className) {
        String normalized = className.trim();
        if (normalized.startsWith("L") && normalized.endsWith(";")) {
            return normalized;
        }
        return "L" + normalized.replace('.', '/') + ";";
    }

    private static byte[] buildStringData(String value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUleb128(out, value.length());
        writeMutf8(out, value);
        out.write(0);
        return out.toByteArray();
    }

    /**
     * Generates a code_item for:
     * <pre>
     *   invoke-direct {v0}, superInitIdx
     *   return-void
     * </pre>
     */
    private static byte[] buildCodeItem(int superInitIdx) {
        // insns: 4 code units (8 bytes):
        //   0x1070 = invoke-direct {p0} (format 35c: op=0x70, A=1)
        //   superInitIdx
        //   0x0000 = v0 (p0)
        //   0x000e = return-void
        ByteBuffer buf = ByteBuffer.allocate(16 + 8).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 1);            // registers_size
        buf.putShort((short) 1);            // ins_size (this)
        buf.putShort((short) 1);            // outs_size (this for super.<init>)
        buf.putShort((short) 0);            // tries_size
        buf.putInt(0);                      // debug_info_off
        buf.putInt(4);                      // insns_size (in 16-bit code units)
        buf.putShort((short) 0x1070);       // invoke-direct {p0}
        buf.putShort((short) superInitIdx); // method@BBBB
        buf.putShort((short) 0x0000);       // reg v0
        buf.putShort((short) 0x000e);       // return-void
        return buf.array();
    }

    private static byte[] buildClassData(int subInitIdx, int ignored, int codeOff) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeUleb128(out, 0); // static_fields_size
        writeUleb128(out, 0); // instance_fields_size
        writeUleb128(out, 1); // direct_methods_size
        writeUleb128(out, 0); // virtual_methods_size
        // direct_method[0]: <init>()V
        writeUleb128(out, subInitIdx);
        writeUleb128(out, ACC_PUBLIC | ACC_CONSTRUCTOR);
        writeUleb128(out, codeOff);
        return out.toByteArray();
    }

    private static byte[] buildMapList(
            int stringIdsOff, int stringIdsSize,
            int typeIdsOff, int typeIdsSize,
            int protoIdsOff, int protoIdsSize,
            int methodIdsOff, int methodIdsSize,
            int classDefsOff, int classDefsSize,
            int stringDataOff, int stringDataSize,
            int codeOff, int codeSize,
            int classDataOff, int classDataSize,
            int mapOff
    ) {
        int[][] items = {
                {TYPE_HEADER, 1, 0},
                {TYPE_STRING_ID, stringIdsSize, stringIdsOff},
                {TYPE_TYPE_ID, typeIdsSize, typeIdsOff},
                {TYPE_PROTO_ID, protoIdsSize, protoIdsOff},
                {TYPE_METHOD_ID, methodIdsSize, methodIdsOff},
                {TYPE_CLASS_DEF, classDefsSize, classDefsOff},
                {TYPE_STRING_DATA, stringDataSize, stringDataOff},
                {TYPE_CODE, codeSize, codeOff},
                {TYPE_CLASS_DATA, classDataSize, classDataOff},
                {TYPE_MAP_LIST, 1, mapOff},
        };
        ByteBuffer buf = ByteBuffer.allocate(4 + items.length * 12).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(items.length);
        for (int[] item : items) {
            buf.putShort((short) item[0]);
            buf.putShort((short) 0);
            buf.putInt(item[1]);
            buf.putInt(item[2]);
        }
        return buf.array();
    }

    private static void writeUleb128(ByteArrayOutputStream out, int value) {
        int v = value;
        do {
            int b = v & 0x7f;
            v >>>= 7;
            if (v != 0) b |= 0x80;
            out.write(b);
        } while (v != 0);
    }

    private static void writeMutf8(ByteArrayOutputStream out, String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != 0 && c < 0x80) {
                out.write(c);
            } else if (c < 0x800) {
                out.write(0xc0 | (0x1f & (c >> 6)));
                out.write(0x80 | (0x3f & c));
            } else {
                out.write(0xe0 | (0x0f & (c >> 12)));
                out.write(0x80 | (0x3f & (c >> 6)));
                out.write(0x80 | (0x3f & c));
            }
        }
    }

    private static void writeBytes(ByteArrayOutputStream out, byte[] bytes) {
        try {
            out.write(bytes);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void align4(ByteArrayOutputStream out) {
        int rem = out.size() & 3;
        if (rem != 0) {
            for (int i = 0; i < 4 - rem; i++) out.write(0);
        }
    }
}
