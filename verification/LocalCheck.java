package relaylab;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
public class LocalCheck {
    static void check(boolean ok, String name) { if (!ok) throw new AssertionError(name); System.out.println("PASS " + name); }
    public static void main(String[] args) throws Exception {
        byte[] id = Wire.id();
        byte[] request = ByteBuffer.allocate(20).putShort((short) 3).putShort((short) 0).putInt(Wire.COOKIE).put(id).array();
        check(Arrays.equals(Wire.parse(request).id(), id), "header and transaction ID");
        byte[] realm = "relaylab".getBytes(), key = Wire.key("fixture", realm, "fixture_only");
        byte[] signed = Wire.sign(request, "fixture", realm, new byte[]{1,2,3}, key);
        check(Wire.integrity(Wire.parse(signed), key), "integrity round trip");
        signed[signed.length-1] ^= 1;
        check(!Wire.integrity(Wire.parse(signed), key), "modified integrity rejected");
        byte[] xor = ByteBuffer.allocate(8).putShort((short)1).putShort((short)(49160 ^ (Wire.COOKIE >>> 16))).putInt(0xAC1E5002 ^ Wire.COOKIE).array();
        check(Wire.address(xor).getPort()==49160 && Wire.address(xor).getAddress().getHostAddress().equals("172.30.80.2"), "IPv4 XOR fixture");
        Report r = new Report(); byte[] a = Wire.payload(256,1,1), b = Wire.payload(256,1,2);
        r.verify(a,a.clone(),System.nanoTime()); r.verify(a,a.clone(),System.nanoTime()); b[20] ^= 1; byte[] c=b.clone(); c[20]^=1; r.verify(b,c,System.nanoTime()); r.verify(b,null,System.nanoTime());
        check(r.verified==1 && r.duplicate==1 && r.mismatch==1 && r.timeout==1, "echo counters and byte comparison");
        List<Double> xs=java.util.stream.IntStream.rangeClosed(1,20).mapToDouble(i->i).boxed().toList();
        check(Report.percentile(xs,.5)==10 && Report.percentile(xs,.95)==19,"nearest-rank p50/p95");
        Limits l=new Limits(20); l.operations=900; l.sent=900;
        boolean denied=false; try {l.validateSend(20,false);}catch(java.io.IOException e){denied=true;}
        check(denied && l.interval==50000000,"rate and operation budget"); l.validateSend(20,true); l.stopped.set(true);
        denied=false; try {l.check(l.operationsEnd,false);}catch(java.io.IOException e){denied=true;}
        check(denied,"cancellation");
    }
}
