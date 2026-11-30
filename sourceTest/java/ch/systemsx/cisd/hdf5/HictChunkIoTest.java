package ch.systemsx.cisd.hdf5;

import static hdf.hdf5lib.HDF5Constants.H5P_DEFAULT;
import static hdf.hdf5lib.HDF5Constants.H5S_ALL;
import static org.junit.Assert.*;

import hdf.hdf5lib.H5;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class HictChunkIoTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private static final int SIZE = 19, CHUNK = 8;

    private static byte[] transpose(byte[] data, int width, boolean encode) {
        byte[] out = new byte[data.length];
        for (int i = 0; i < data.length; i++) {
            int j = (i % width) * (data.length / width) + i / width;
            if (encode) out[j] = data[i]; else out[i] = data[j];
        }
        return out;
    }

    private static byte[] readValues(IHDF5Reader reader, String path, int type) {
        ByteBuffer bytes = ByteBuffer.allocate(SIZE * (type == 0 ? 4 : 8)).order(ByteOrder.LITTLE_ENDIAN);
        if (type == 0) for (int v : reader.int32().readArray(path)) bytes.putInt(v);
        if (type == 1) for (long v : reader.int64().readArray(path)) bytes.putLong(v);
        if (type == 2) for (double v : reader.float64().readArray(path)) bytes.putDouble(v);
        return bytes.array();
    }

    @Test public void rejectsInvalidChunkArguments() throws Exception {
        File file = tmp.newFile();
        try (IHDF5Writer writer = HDF5Factory.open(file)) {
            writer.int32().writeArray("/flat", new int[SIZE], HDF5IntStorageFeatures.INT_CONTIGUOUS);
            writer.int32().createArray("/chunks", SIZE, CHUNK, HDF5IntStorageFeatures.createDeflation(1));
            writer.int32().writeArrayBlockWithOffset("/chunks", new int[SIZE], SIZE, 0);
        }
        try (IHDF5Reader reader = HDF5Factory.openForReading(file);
             HDF5DataSet chunks = reader.object().openDataSet("/chunks");
             HDF5DataSet flat = reader.object().openDataSet("/flat")) {
            long id = chunks.getDataSetId();
            long[] origin = {0};
            byte[] small = {(byte) 0x5a};
            assertThrows(IllegalArgumentException.class,
                    () -> H5.H5Dread_chunk(id, H5P_DEFAULT, origin, new int[1], small));
            assertEquals((byte) 0x5a, small[0]);
            for (long[] bad : new long[][]{{-1}, {SIZE}, {}, {0, 0}}) {
                assertThrows(IllegalArgumentException.class, () -> H5.H5Dget_chunk_storage_size(id, bad));
            }
            assertThrows(IllegalArgumentException.class,
                    () -> H5.H5Dget_chunk_info(id, H5S_ALL, 0, origin, new int[1], new long[1]));
            assertThrows(hdf.hdf5lib.exceptions.HDF5LibraryException.class,
                    () -> H5.H5Dget_num_chunks(flat.getDataSetId(), H5S_ALL));
        }
    }

    @Test public void roundTrip() throws Exception {
        for (int type = 0; type < 3; type++)
            for (byte level : new byte[]{1,6,9})
                for (boolean shuffle : new boolean[]{false,true}) check(type, level, shuffle);
    }

    private void check(int type, byte level, boolean shuffle) throws Exception {
        File file = tmp.newFile();
        int width = type == 0 ? 4 : 8;
        HDF5IntStorageFeatures ints = HDF5IntStorageFeatures.build().noScaling().deflateLevel(level).shuffleBeforeDeflate(shuffle).features();
        HDF5FloatStorageFeatures floats = HDF5FloatStorageFeatures.build().noScaling().deflateLevel(level).shuffleBeforeDeflate(shuffle).features();
        byte[] expected;
        try (IHDF5Writer w = HDF5Factory.open(file)) {
            for (String p : new String[]{"/src","/dst"}) {
                if (type == 0) w.int32().createArray(p,SIZE,CHUNK,ints);
                if (type == 1) w.int64().createArray(p,SIZE,CHUNK,ints);
                if (type == 2) w.float64().createArray(p,SIZE,CHUNK,floats);
            }
            int[] a = new int[SIZE]; long[] b = new long[SIZE]; double[] c = new double[SIZE];
            for (int i=0; i<SIZE; i++) { a[i]=i*321-97; b[i]=(1L<<42)-i*191; c[i]=0.125-i*1.5; }
            if (type==0) w.int32().writeArrayBlockWithOffset("/src",a,SIZE,0);
            if (type==1) w.int64().writeArrayBlockWithOffset("/src",b,SIZE,0);
            if (type==2) w.float64().writeArrayBlockWithOffset("/src",c,SIZE,0);
        }
        try (IHDF5Writer w = HDF5Factory.open(file);
             HDF5DataSet src = w.object().openDataSet("/src");
             HDF5DataSet dst = w.object().openDataSet("/dst")) {
            expected = readValues(w,"/src",type);
            long id = src.getDataSetId();
            assertEquals(3,H5.H5Dget_num_chunks(id,H5S_ALL));
            Set<Long> addresses = new HashSet<Long>(), origins = new HashSet<Long>();
            for (int i=0; i<3; i++) {
                long[] pos=new long[1], info=new long[2]; int[] mask=new int[1];
                H5.H5Dget_chunk_info(id,H5S_ALL,i,pos,mask,info);
                assertTrue(info[0]>=0 && addresses.add(info[0]));
                assertTrue(origins.add(pos[0]));
                int storedMask = mask[0];
                assertEquals(info[1],H5.H5Dget_chunk_storage_size(id,pos));
                byte[] raw=new byte[Math.toIntExact(info[1])];
                H5.H5Dread_chunk(id,H5P_DEFAULT,pos,mask,raw);
                assertEquals(storedMask,mask[0]);
                byte[] decoded=new byte[CHUNK*width];
                InputStream stored = new ByteArrayInputStream(raw);
                boolean deflated = (storedMask & (shuffle ? 2 : 1)) == 0;
                try (DataInputStream in=new DataInputStream(deflated ? new InflaterInputStream(stored) : stored)) {
                    in.readFully(decoded); assertEquals(-1,in.read());
                }
                if (shuffle && (storedMask & 1) == 0) decoded=transpose(decoded,width,false);
                int start=Math.toIntExact(pos[0])*width, end=Math.min(start+decoded.length,expected.length);
                assertArrayEquals(Arrays.copyOfRange(expected,start,end), Arrays.copyOf(decoded,end-start));
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                Deflater codec=new Deflater(level);
                try (DeflaterOutputStream zipped=new DeflaterOutputStream(out,codec)) {
                    zipped.write(shuffle ? transpose(decoded,width,true) : decoded);
                } finally { codec.end(); }
                H5.H5Dwrite_chunk(dst.getDataSetId(),H5P_DEFAULT,0,pos,out.toByteArray());
            }
            assertEquals(new HashSet<Long>(Arrays.asList(0L,8L,16L)),origins);
        }
        try (IHDF5Reader r=HDF5Factory.openForReading(file)) {
            assertArrayEquals(expected,readValues(r,"/dst",type));
        }
        String dump=System.getProperty("hict.h5dump");
        if (dump!=null) {
            File binary=tmp.newFile();
            Process proc=new ProcessBuilder(dump,"-d","/dst","-b","LE","-o",binary.toString(),file.toString()).inheritIO().start();
            assertEquals(0,proc.waitFor());
            assertArrayEquals(expected,Files.readAllBytes(binary.toPath()));
        }
    }
}
