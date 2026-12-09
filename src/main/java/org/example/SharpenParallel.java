package org.example;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


public class SharpenParallel {

    static final int[] THREADS = {1, 2, 4, 6, 8, 10, 12, 14, 16};
    static final int RUNS = 15;
    static final int WARMUP = 5;

    static int W, H;
    static int[] src, dst;

    static void processRows(int yFrom, int yTo) {
        for (int y = yFrom; y < yTo; y++) {
            int rm = Math.max(y - 1, 0) * W;
            int ro = y * W;
            int rp = Math.min(y + 1, H - 1) * W;
            for (int x = 0; x < W; x++) {
                int xm = Math.max(x - 1, 0);
                int xp = Math.min(x + 1, W - 1);

                int p0 = src[ro + x];
                int p1 = src[rm + xm], p2 = src[rm + x], p3 = src[rm + xp];
                int p4 = src[ro + xm],                   p5 = src[ro + xp];
                int p6 = src[rp + xm], p7 = src[rp + x], p8 = src[rp + xp];

                int out = p0 & 0xFF000000;
                for (int s = 16; s >= 0; s -= 8) {
                    int sum8 = ((p1 >> s) & 0xFF) + ((p2 >> s) & 0xFF) + ((p3 >> s) & 0xFF)
                            + ((p4 >> s) & 0xFF) + ((p5 >> s) & 0xFF)
                            + ((p6 >> s) & 0xFF) + ((p7 >> s) & 0xFF) + ((p8 >> s) & 0xFF);
                    int v = 9 * ((p0 >> s) & 0xFF) - sum8;
                    if (v < 0) v = 0; else if (v > 255) v = 255;
                    out |= v << s;
                }
                dst[ro + x] = out;
            }
        }
    }

    static double runParallel(int p) throws Exception {
        long t0 = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(p);
        List<Callable<Void>> tasks = new ArrayList<>(p);
        for (int k = 0; k < p; k++) {
            final int from = (int) ((long) H * k / p);
            final int to = (int) ((long) H * (k + 1) / p);
            tasks.add(() -> { processRows(from, to); return null; });
        }
        pool.invokeAll(tasks);
        pool.shutdown();
        return (System.nanoTime() - t0) / 1e6;
    }

    static double measureOverhead(int p) throws Exception {
        int n = 50;
        double[] t = new double[n];
        for (int i = 0; i < n; i++) {
            long t0 = System.nanoTime();
            ExecutorService pool = Executors.newFixedThreadPool(p);
            List<Callable<Void>> tasks = new ArrayList<>(p);
            for (int k = 0; k < p; k++) tasks.add(() -> null);
            pool.invokeAll(tasks);
            pool.shutdown();
            t[i] = (System.nanoTime() - t0) / 1e6;
        }
        return median(t);
    }

    static double median(double[] a) {
        double[] c = a.clone();
        Arrays.sort(c);
        int n = c.length;
        return n % 2 == 1 ? c[n / 2] : (c[n / 2 - 1] + c[n / 2]) / 2.0;
    }

    static BufferedImage generateTestImage(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Random rnd = new Random(42);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int r = x * 255 / w, g = y * 255 / h, b = ((x / 64 + y / 64) % 2) * 200;
                r = Math.min(255, Math.max(0, r + rnd.nextInt(41) - 20));
                img.setRGB(x, y, (r << 16) | (g << 8) | b);
            }
        return img;
    }

    public static void main(String[] args) throws Exception {
        //1 Загрузка
        BufferedImage image = args.length > 0 ? ImageIO.read(new File(args[0]))
                : generateTestImage(4000, 3000);
        String outPath = args.length > 1 ? args[1] : "result.png";
        W = image.getWidth();
        H = image.getHeight();
        src = new int[W * H];
        dst = new int[W * H];
        image.getRGB(0, 0, W, H, src, 0, W);
        System.out.printf("Изображение %dx%d (%.1f Мп), логических ядер: %d%n",
                W, H, W * H / 1e6, Runtime.getRuntime().availableProcessors());

        //2 Прогрев JIT
        for (int i = 0; i < WARMUP; i++) runParallel(4);

        // 3 Measurements
        double[] med = new double[THREADS.length];
        for (int k = 0; k < THREADS.length; k++) {
            double[] times = new double[RUNS];
            for (int r = 0; r < RUNS; r++) times[r] = runParallel(THREADS[k]);
            med[k] = median(times);
            System.out.printf("p=%2d  median = %8.2f мс%n", THREADS[k], med[k]);
        }

        // 4 Theoretical model
        double T1 = med[0];
        double tau = T1 / ((double) W * H);
        System.out.printf("%nВремя такта tau = %.2f нс/пиксель%n", tau * 1e6);

        try (PrintWriter pw = new PrintWriter("results.csv")) {
            pw.println("p;T_practice_ms;T_theory_ms;speedup;efficiency;overhead_ms");
            System.out.println("\n p | T_практ, мс | T_теор, мс | S = T1/Tp | E = S/p | накл., мс");
            double o1 = measureOverhead(1);
            for (int k = 0; k < THREADS.length; k++) {
                int p = THREADS[k];
                double ov = measureOverhead(p);
                double Tt = (T1 - o1) / p + ov;
                double S = T1 / med[k];
                double E = S / p;
                System.out.printf("%2d | %11.2f | %10.2f | %9.2f | %7.2f | %8.3f%n", p, med[k], Tt, S, E, ov);
                pw.printf("%d;%.3f;%.3f;%.3f;%.3f;%.4f%n", p, med[k], Tt, S, E, ov);
            }
        }

        runParallel(Runtime.getRuntime().availableProcessors());
        BufferedImage out = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        out.setRGB(0, 0, W, H, dst, 0, W);
        ImageIO.write(out, "png", new File(outPath));
        System.out.println("\nРезультат: " + outPath + ", таблица: results.csv");
    }
}
