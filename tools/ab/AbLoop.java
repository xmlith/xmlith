import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import io.github.xmlith.XmlSource;
import io.github.xmlith.bench.LightConsumers;
import io.github.xmlith.bench.NativeConsumers;
import io.github.xmlith.bench.NativeProjections;
import io.github.xmlith.bench.Projections;
import io.github.xmlith.bench.StaxEngine;
import io.github.xmlith.core.XmlEngine;

/**
 * One A/B measurement in a fresh JVM (tools/ab.sh). Compiled against each jar under test, so it only uses API
 * present in every compared revision. Modes:
 *   time  <workload> <engine> <fixture> <warmupSec> <measureSec>  -> ops, wall ns, process CPU ns, allocated bytes
 *   count <workload> <engine> <fixture> <ops>                     -> runs exactly <ops> operations (instruction counting)
 * Workloads: raw (B01 rawEvents), p3-3 (3-of-20), p3-20 (20-of-20), bind-read (P2-v1 C03 read into the TX model, reference engine = the hand-written binder over that StAX engine, Addition for the BindingReader A/B).
 * Engines: NATIVE,
 * AALTO, WOODSTOX, JDK.
 */
public class AbLoop {
    static byte[] xml;
    static XmlEngine nat = XmlEngine.secure();
    static StaxEngine stax;
    static javax.xml.stream.XMLInputFactory f;

    static io.github.xmlith.bench.bind.P2Binders.Reader binder;

    static io.github.xmlith.bench.P4Rows.Row validator;

    static String fixture;

    static long op(String w, String e) throws Exception {
        if (w.equals("bind-read")) {
            if (binder == null) {
                binder = io.github.xmlith.bench.bind.P2Binders.reader(e.equals("NATIVE") ? "NATIVE" : "HAND_" + e,
                        io.github.xmlith.bench.bind.Transactions.class);
            }
            return binder.read(xml) == null ? 0 : 1;
        }
        if (w.equals("validate")) {
            // P4 regression: native record validation (A/B of two builds; P4-v1 row NATIVE)
            if (validator == null) {
                validator = io.github.xmlith.bench.P4Rows.row(e.equals("NATIVE") ? "NATIVE" : "JDK_STREAM", fixture);
            }
            return validator.validate(xml).valid() ? 1 : 0;
        }
        if (e.equals("NATIVE")) {
            return switch (w) {
                case "raw" -> NativeConsumers.rawEvents(nat.open(XmlSource.bytes(xml)));
                case "p3-3" -> NativeProjections.threeOfTwenty(nat, xml).records;
                case "p3-20" -> NativeProjections.twentyOfTwenty(nat, xml).records;
                default -> throw new IllegalArgumentException(w);
            };
        }
        return switch (w) {
            case "raw" -> LightConsumers.rawEvents(stax.open(f, xml));
            case "p3-3" -> Projections.threeOfTwenty(stax, f, xml).records;
            case "p3-20" -> Projections.twentyOfTwenty(stax, f, xml).records;
            default -> throw new IllegalArgumentException(w);
        };
    }

    public static void main(String[] a) throws Exception {
        String mode = a[0];
        String w = a[1];
        String e = a[2];
        xml = Files.readAllBytes(Path.of("testdata/generated/m0-v1/" + a[3] + ".xml"));
        fixture = a[3];
        if (!e.equals("NATIVE")) {
            stax = StaxEngine.valueOf(e);
            f = stax.newFactory();
        }
        long sink = 0;
        if (mode.equals("count")) {
            int n = Integer.parseInt(a[4]);
            for (int i = 0; i < n; i++) {
                sink += op(w, e);
            }
            System.out.println("sink " + sink);
            return;
        }
        long warm = System.nanoTime() + (long) (Double.parseDouble(a[4]) * 1e9);
        while (System.nanoTime() < warm) {
            sink += op(w, e);
        }
        System.gc();
        com.sun.management.ThreadMXBean tb = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        com.sun.management.OperatingSystemMXBean os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        long alloc0 = tb.getCurrentThreadAllocatedBytes();
        long cpu0 = os.getProcessCpuTime();
        long t0 = System.nanoTime();
        long end = t0 + (long) (Double.parseDouble(a[5]) * 1e9);
        long ops = 0;
        long t;
        do {
            sink += op(w, e);
            ops++;
            t = System.nanoTime();
        } while (t < end);
        long cpu = os.getProcessCpuTime() - cpu0;
        long alloc = tb.getCurrentThreadAllocatedBytes() - alloc0;
        System.out.printf(java.util.Locale.ROOT, "result ops=%d wall_ns=%d cpu_ns=%d alloc=%d bytes=%d sink=%d%n", ops, t - t0, cpu, alloc,
                xml.length, sink);
    }
}
