import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Summarizes tools/ab.sh output: per workload, medians over rounds of MiB/s, CPU ns/B, alloc B/op and
 * instructions/op for A, B and the Aalto reference; B/A ratios (median of per-round ratios, so host drift between
 * rounds cancels) with min–max; B vs Aalto in the same round. Screening-grade development evidence only.
 */
public class AbSummary {
    record M(double mibps, double cpuNsPerB, double allocPerOp, double instrPerOp) {
    }

    static double median(List<Double> l) {
        double[] a = l.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return a.length == 0 ? Double.NaN : a.length % 2 == 1 ? a[a.length / 2] : (a[a.length / 2 - 1] + a[a.length / 2]) / 2;
    }

    static String f(double v, int d) {
        return Double.isNaN(v) ? "n/a" : String.format(Locale.ROOT, "%." + d + "f", v);
    }

    public static void main(String[] args) throws Exception {
        List<String> lines = Files.readAllLines(Path.of(args[0]));
        Map<String, Map<String, Map<String, M>>> data = new LinkedHashMap<>(); // workload:fixture -> round -> side -> M
        for (String l : lines.subList(1, lines.size())) {
            String[] c = l.split(",");
            double ops = Double.parseDouble(c[5]);
            double wall = Double.parseDouble(c[6]);
            double bytes = Double.parseDouble(c[9]);
            M m = new M(ops * bytes / 1048576.0 / (wall / 1e9), Double.parseDouble(c[7]) / (ops * bytes), Double.parseDouble(c[8]) / ops,
                    Double.parseDouble(c[10]));
            data.computeIfAbsent(c[2] + ":" + c[4], k -> new LinkedHashMap<>()).computeIfAbsent(c[0], k -> new LinkedHashMap<>()).put(c[1], m);
        }
        StringBuilder sb = new StringBuilder("# Interleaved A/B summary (development evidence; never a gate result)\n\n");
        sb.append("Ratios are medians of per-round ratios (same round, adjacent JVMs), so slow host drift cancels. "
                + "MiB/s and instructions: B/A > 1 means B is faster / executes more instructions.\n\n");
        sb.append("| workload | A MiB/s | B MiB/s | B/A time ratio (min–max) | B/A CPU ns/B | B/A instr/op | A alloc B/op | B alloc B/op | Aalto MiB/s | B / Aalto |\n");
        sb.append("|---|---:|---:|---|---:|---:|---:|---:|---:|---:|\n");
        List<Double> geoP1 = new ArrayList<>();
        List<Double> geoP1Instr = new ArrayList<>();
        for (var e : data.entrySet()) {
            List<Double> a = new ArrayList<>(), b = new ArrayList<>(), r = new ArrayList<>(), tr = new ArrayList<>(), cr = new ArrayList<>(),
                    ir = new ArrayList<>(), aa = new ArrayList<>(), ba = new ArrayList<>(), vs = new ArrayList<>();
            for (Map<String, M> round : e.getValue().values()) {
                M ma = round.get("A");
                M mb = round.get("B");
                M mr = round.get("R");
                if (ma != null && mb != null) {
                    a.add(ma.mibps());
                    b.add(mb.mibps());
                    tr.add(mb.mibps() / ma.mibps());
                    cr.add(mb.cpuNsPerB() / ma.cpuNsPerB());
                    ir.add(mb.instrPerOp() / ma.instrPerOp());
                    aa.add(ma.allocPerOp());
                    ba.add(mb.allocPerOp());
                }
                if (mr != null) {
                    r.add(mr.mibps());
                    if (mb != null) {
                        vs.add(mb.mibps() / mr.mibps());
                    }
                }
            }
            double t = median(tr);
            sb.append("| ").append(e.getKey()).append(" | ").append(f(median(a), 1)).append(" | ").append(f(median(b), 1)).append(" | **")
                    .append(f(t, 3)).append("** (").append(f(tr.stream().mapToDouble(x -> x).min().orElse(Double.NaN), 3)).append("–")
                    .append(f(tr.stream().mapToDouble(x -> x).max().orElse(Double.NaN), 3)).append(") | ").append(f(median(cr), 3))
                    .append(" | ").append(f(median(ir), 3)).append(" | ").append(f(median(aa), 0)).append(" | ").append(f(median(ba), 0))
                    .append(" | ").append(f(median(r), 1)).append(" | ").append(f(median(vs), 3)).append(" |\n");
            if (e.getKey().startsWith("raw:") && !e.getKey().contains("C01")) {
                geoP1.add(median(vs));
                geoP1Instr.add(t);
            }
        }
        if (!geoP1.isEmpty()) {
            sb.append("\nGeomean over raw rows: B / Aalto ").append(f(geo(geoP1), 3)).append(", B/A time ").append(f(geo(geoP1Instr), 3))
                    .append(" (").append(geoP1.size()).append(" fixtures). Aalto here is a drift reference measured in the same round, "
                    + "not the frozen P1 protocol.\n");
        }
        System.out.print(sb);
    }

    static double geo(List<Double> l) {
        return Math.exp(l.stream().mapToDouble(Math::log).average().orElse(Double.NaN));
    }
}
