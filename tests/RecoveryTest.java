// SPDX-License-Identifier: GPL-3.0-only
package org.diemobile.recovery;
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class RecoveryTest {
    static int checks=0;
    static void check(boolean b,String msg) { if(!b) throw new AssertionError(msg); checks++; }
    static void box(DataOutputStream d,String type,int declared,int data) throws IOException {
        d.writeInt(declared);d.writeBytes(type);d.write(new byte[data]);
    }
    public static void main(String[] args) throws Exception {
        Path p=Files.createTempFile("glass", ".mp4");
        try {
            try(DataOutputStream d=new DataOutputStream(Files.newOutputStream(p))) {
                box(d,"ftyp",12,4);box(d,"mdat",48,10);
            }
            byte[] before=Files.readAllBytes(p);
            var r=IsoBmffScan.scan(p,20);
            check(r.stop==IsoBmffScan.Stop.TRUNCATED_BOX,"truncation");
            check(r.mediaWithoutObservedMovieBox(),"missing observed moov");
            check(r.boxes.get(1).offset==12&&r.boxes.get(1).availableSize==18,"exact byte range");
            check(Arrays.equals(before,Files.readAllBytes(p)),"input unchanged");
            check(IsoBmffScan.scan(p,1).stop==IsoBmffScan.Stop.BOX_LIMIT,"limit explicit");
            try(DataOutputStream d=new DataOutputStream(Files.newOutputStream(p))) {box(d,"free",3,0);}
            check(IsoBmffScan.scan(p,10).stop==IsoBmffScan.Stop.INVALID_SIZE,"invalid small size");
            try(DataOutputStream d=new DataOutputStream(Files.newOutputStream(p))) {d.writeInt(1);d.writeBytes("mdat");d.writeLong(-1);}
            check(IsoBmffScan.scan(p,10).stop==IsoBmffScan.Stop.INVALID_SIZE,"unsigned overflow");
            try(DataOutputStream d=new DataOutputStream(Files.newOutputStream(p))) {d.writeInt(1);d.writeBytes("mdat");d.writeLong(16);}
            check(IsoBmffScan.scan(p,10).boxes.get(0).complete(),"64-bit size");
            try(DataOutputStream d=new DataOutputStream(Files.newOutputStream(p))) {box(d,"mdat",0,5);}
            check(IsoBmffScan.scan(p,10).boxes.get(0).extendsToEof,"zero size extends to EOF");
            Files.write(p,new byte[]{0,0,0});
            check(IsoBmffScan.scan(p,10).stop==IsoBmffScan.Stop.TRUNCATED_HEADER,"short header");
            try (RandomAccessFile sparse = new RandomAccessFile(p.toFile(), "rw")) {
                long position = 5L * 1024 * 1024 * 1024;
                sparse.setLength(position + 8);
                sparse.seek(0);
                sparse.writeInt(1);
                sparse.writeBytes("mdat");
                sparse.writeLong(position);
                sparse.seek(position);
                sparse.writeInt(8);
                sparse.writeBytes("free");
                var sparseReport = IsoBmffScan.scan(sparse.getChannel(), 10, () -> false);
                check(sparseReport.stop == IsoBmffScan.Stop.EOF, "sparse input completes");
                check(sparseReport.boxes.get(1).offset == position, "64-bit physical offset");
                check(sparse.getFilePointer() == position + 8, "positional channel reads");
                try {
                    IsoBmffScan.scan(sparse.getChannel(), 10, () -> true);
                    throw new AssertionError("Cancelled box scan succeeded");
                } catch (InterruptedIOException expected) {
                    check(true, "cancelled box scan");
                }
            }
            var t=new ReferencePlan.Facts("h264","abc",null,"aac",1920,1080);
            var unknown=new ReferencePlan.Candidate("unknown",new ReferencePlan.Facts(null,null,null,null,null,null));
            var match=new ReferencePlan.Candidate("match",t);
            var mismatch=new ReferencePlan.Candidate("mismatch",new ReferencePlan.Facts("hevc","def",null,"opus",1280,720));
            var ranked=ReferencePlan.rank(t,Arrays.asList(mismatch,unknown,match));
            check(ranked.size()==3,"all candidates retained");
            check(ranked.get(0).candidate.id.equals("match"),"match first");
            check(ranked.get(1).score==0,"unknown neutral");
            check(ranked.get(2).candidate.id.equals("mismatch"),"mismatch still scheduled");
            if(args.length==2) {
                var healthy=IsoBmffScan.scan(Paths.get(args[0]),100);
                var broken=IsoBmffScan.scan(Paths.get(args[1]),100);
                check(healthy.containsComplete("moov")&&healthy.containsComplete("mdat"),"real healthy MP4");
                check(broken.mediaWithoutObservedMovieBox(),"real missing-moov fixture");
            }
            System.out.println("PASS: "+checks+" checks");
        } finally {Files.deleteIfExists(p);}
    }
}
