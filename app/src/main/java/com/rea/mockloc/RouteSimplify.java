package com.rea.mockloc;

import java.util.PriorityQueue;

/**
 * 1.9.27：长轨迹沿道路规划前的关键点抽稀。
 *
 * 导入的 GPX/KML 路线可能有几百到 5000 个点，远超高德一次请求能带的途经点上限（16 个）。
 * 这里用「最大偏离优先分裂」的 Douglas-Peucker 变体，把原始轨迹压缩成不超过 maxPoints 个关键锚点：
 * 每次挑当前误差最大的线段，把离该线段最远的点保留下来并继续一分为二，直到点数够用或误差小于 0.5m。
 * 起点、终点和沿途主要拐弯都会被保留；所有锚点仍取自原始轨迹点，再交给路网规划沿真实道路走。
 */
final class RouteSimplify {
    private static final double MIN_ERROR_METERS = 0.5;

    private RouteSimplify() {
    }

    static double[][] simplify(double[] lats, double[] lngs, int maxPoints) {
        int n = Math.min(lats == null ? 0 : lats.length, lngs == null ? 0 : lngs.length);
        if (n <= 2 || maxPoints <= 2) {
            double[] a = new double[Math.max(0, n)];
            double[] b = new double[Math.max(0, n)];
            for (int i = 0; i < n; i++) {
                a[i] = lats[i];
                b[i] = lngs[i];
            }
            return new double[][]{a, b};
        }
        boolean[] keep = new boolean[n];
        keep[0] = true;
        keep[n - 1] = true;
        int count = 2;
        PriorityQueue<Seg> pq = new PriorityQueue<Seg>();
        Seg first = makeSeg(lats, lngs, 0, n - 1);
        if (first != null) {
            pq.add(first);
        }
        while (count < maxPoints && !pq.isEmpty()) {
            Seg s = pq.poll();
            if (s.maxDist < MIN_ERROR_METERS) {
                break;
            }
            int best = s.bestIndex;
            if (best <= s.left || best >= s.right || keep[best]) {
                continue;
            }
            keep[best] = true;
            count++;
            Seg a = makeSeg(lats, lngs, s.left, best);
            Seg b = makeSeg(lats, lngs, best, s.right);
            if (a != null) {
                pq.add(a);
            }
            if (b != null) {
                pq.add(b);
            }
        }
        double[] outLat = new double[count];
        double[] outLng = new double[count];
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (keep[i]) {
                outLat[k] = lats[i];
                outLng[k] = lngs[i];
                k++;
            }
        }
        return new double[][]{outLat, outLng};
    }

    private static Seg makeSeg(double[] lats, double[] lngs, int left, int right) {
        if (right - left <= 1) {
            return null;
        }
        int best = -1;
        double bestDist = -1;
        for (int i = left + 1; i < right; i++) {
            double d = pointToSegmentMeters(lats[i], lngs[i], lats[left], lngs[left], lats[right], lngs[right]);
            if (d > bestDist) {
                bestDist = d;
                best = i;
            }
        }
        if (best < 0) {
            return null;
        }
        return new Seg(left, right, best, bestDist);
    }

    /** 点到线段距离（米）：以点为原点的局部平面近似，几千点以内误差可忽略 */
    private static double pointToSegmentMeters(double lat, double lng,
                                               double aLat, double aLng, double bLat, double bLng) {
        double my = 110540.0;
        double mx = 111320.0 * Math.cos(Math.toRadians(lat));
        double ax = (aLng - lng) * mx, ay = (aLat - lat) * my;
        double bx = (bLng - lng) * mx, by = (bLat - lat) * my;
        double dx = bx - ax, dy = by - ay;
        double len2 = dx * dx + dy * dy;
        double t = len2 <= 1e-9 ? 0.0 : (-ax * dx - ay * dy) / len2;
        if (t < 0) {
            t = 0;
        } else if (t > 1) {
            t = 1;
        }
        double px = ax + t * dx, py = ay + t * dy;
        return Math.sqrt(px * px + py * py);
    }

    private static final class Seg implements Comparable<Seg> {
        final int left, right, bestIndex;
        final double maxDist;

        Seg(int left, int right, int bestIndex, double maxDist) {
            this.left = left;
            this.right = right;
            this.bestIndex = bestIndex;
            this.maxDist = maxDist;
        }

        @Override
        public int compareTo(Seg o) {
            return Double.compare(o.maxDist, this.maxDist);
        }
    }
}