package com.retrocamera.app;

import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodec;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Read-only inventory of every camera the app can reach, built without assuming a camera count,
 * an id order or a vendor naming scheme.
 *
 * <p>Deliberately independent of the capture path: for now it only reports what it finds, so the
 * real id-to-focal-length mapping can be confirmed on hardware before the zoom ladder depends on
 * it. Nothing here is allowed to throw out of {@link #inspect} — a device that answers some of
 * these questions badly must still start up.
 */
final class LensCatalog {

    /** Xiaomi exposes the 35mm-equivalent focal length directly; prefer it over computing. */
    private static final CameraCharacteristics.Key<Float> VENDOR_EQUIV_FOCAL =
            new CameraCharacteristics.Key<>("com.xiaomi.sensor.info.focalLength35mm", Float.class);

    /** Diagonal of a 36x24mm frame, the basis for a 35mm-equivalent focal length. */
    private static final double FULL_FRAME_DIAGONAL = Math.hypot(36.0, 24.0);

    /** Two entries closer than this are treated as the same physical lens. */
    private static final float SAME_LENS_RATIO = 0.08f;

    /**
     * Upper bound of the id range scanned for cameras the vendor keeps out of the public list.
     * Vendors do not agree on how many ids they hand out, so this is a range, not a list.
     */
    private static final int MAX_PROBED_ID = 32;

    static final class Lens {
        String cameraId = "";
        boolean physical;
        String parentLogicalId;
        boolean publiclyListed;
        /** How many physical lenses this logical camera drives; 0 for a physical entry. */
        int physicalCount;
        int facing = -1;
        float physicalFocalMm = -1f;
        float sensorWidthMm = -1f;
        float sensorHeightMm = -1f;
        float equivalent35mm;
        String focalSource = "unavailable";
        Range<Float> zoomRange;
        Size largestRecordSize;
        float minFocusDistance = -1f;
        boolean describedOk;
        Boolean openable;
    }

    private LensCatalog() {}

    /**
     * Enumerates every camera the platform will describe: the public list first, then any
     * remaining ids in a plausible range. Vendors routinely keep the telephoto out of the public
     * list, so scanning the range is the only portable way to find it. Nothing is assumed about
     * what a given id is — the focal length decides that afterwards.
     */
    static List<Lens> inspect(CameraManager manager) {
        Set<String> publicIds = new LinkedHashSet<>();
        try {
            Collections.addAll(publicIds, manager.getCameraIdList());
        } catch (Exception error) {
            RcLog.e("lens", "camera list unavailable", error);
            return new ArrayList<>();
        }

        Set<String> discovered = new LinkedHashSet<>(publicIds);
        for (int i = 0; i < MAX_PROBED_ID; i++) {
            String id = String.valueOf(i);
            if (discovered.contains(id)) continue;
            try {
                manager.getCameraCharacteristics(id);
                discovered.add(id);
                RcLog.i("lens", "hidden id=" + id + " describes successfully");
            } catch (Exception ignored) {
                // Not present. Absence is the normal case for most of the range.
            }
        }

        List<Lens> lenses = new ArrayList<>();
        for (String id : discovered) {
            CameraCharacteristics characteristics;
            try {
                characteristics = manager.getCameraCharacteristics(id);
            } catch (Exception error) {
                RcLog.w("lens", "id=" + id + " characteristics failed: " + error.getClass().getSimpleName());
                continue;
            }

            Lens logical;
            try {
                logical = describe(characteristics);
            } catch (RuntimeException error) {
                RcLog.w("lens", "id=" + id + " describe failed: " + error.getClass().getSimpleName());
                continue;
            }
            logical.cameraId = id;
            logical.physical = false;
            logical.publiclyListed = publicIds.contains(id);
            lenses.add(logical);

            Set<String> physicalIds;
            try {
                physicalIds = characteristics.getPhysicalCameraIds();
            } catch (Exception error) {
                physicalIds = Collections.emptySet();
            }
            logical.physicalCount = physicalIds.size();

            for (String physicalId : physicalIds) {
                Lens member = new Lens();
                member.cameraId = physicalId;
                member.physical = true;
                member.parentLogicalId = id;
                member.publiclyListed = publicIds.contains(physicalId);
                try {
                    Lens described = describe(manager.getCameraCharacteristics(physicalId));
                    member.facing = described.facing;
                    member.physicalFocalMm = described.physicalFocalMm;
                    member.sensorWidthMm = described.sensorWidthMm;
                    member.sensorHeightMm = described.sensorHeightMm;
                    member.equivalent35mm = described.equivalent35mm;
                    member.focalSource = described.focalSource;
                    member.zoomRange = described.zoomRange;
                    member.largestRecordSize = described.largestRecordSize;
                    member.minFocusDistance = described.minFocusDistance;
                    member.describedOk = true;
                } catch (Exception error) {
                    member.describedOk = false;
                    RcLog.w("lens", "physical " + physicalId + " of " + id
                            + " not describable: " + error.getClass().getSimpleName());
                }
                lenses.add(member);
            }
        }
        return lenses;
    }

    /**
     * Reads one characteristic defensively. Vendor metadata for ids that are not meant for public
     * use can be inconsistent — some report a key that then fails to materialise, so a single bad
     * read must not take down the whole inventory (R-35).
     */
    private static <T> T safeGet(CameraCharacteristics characteristics, CameraCharacteristics.Key<T> key) {
        if (characteristics == null) return null;
        try {
            return characteristics.get(key);
        } catch (RuntimeException error) {
            return null;
        }
    }

    private static Lens describe(CameraCharacteristics characteristics) {
        Lens lens = new Lens();
        lens.describedOk = true;

        Integer facing = safeGet(characteristics, CameraCharacteristics.LENS_FACING);
        lens.facing = facing == null ? -1 : facing;

        float[] focals = safeGet(characteristics, CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        if (focals != null && focals.length > 0) lens.physicalFocalMm = focals[0];

        SizeF sensor = safeGet(characteristics, CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        if (sensor != null) {
            lens.sensorWidthMm = sensor.getWidth();
            lens.sensorHeightMm = sensor.getHeight();
        }

        Float vendor = safeGet(characteristics, VENDOR_EQUIV_FOCAL);
        if (vendor != null && vendor > 0f) {
            lens.equivalent35mm = vendor;
            lens.focalSource = "vendor";
        } else if (lens.physicalFocalMm > 0f && sensor != null
                && sensor.getWidth() > 0f && sensor.getHeight() > 0f) {
            double diagonal = Math.hypot(sensor.getWidth(), sensor.getHeight());
            lens.equivalent35mm = (float) (lens.physicalFocalMm * FULL_FRAME_DIAGONAL / diagonal);
            lens.focalSource = "computed";
        } else {
            lens.equivalent35mm = 0f;
            lens.focalSource = "unavailable";
        }

        if (Build.VERSION.SDK_INT >= 30) {
            lens.zoomRange = safeGet(characteristics, CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        }

        StreamConfigurationMap map = safeGet(characteristics, CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] recordSizes = null;
        try {
            recordSizes = map == null ? null : map.getOutputSizes(MediaCodec.class);
        } catch (RuntimeException error) {
            recordSizes = null;
        }
        if (recordSizes != null && recordSizes.length > 0) {
            Size largest = recordSizes[0];
            for (Size candidate : recordSizes) {
                if ((long) candidate.getWidth() * candidate.getHeight()
                        > (long) largest.getWidth() * largest.getHeight()) largest = candidate;
            }
            lens.largestRecordSize = largest;
        }

        Float minFocus = safeGet(characteristics, CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        lens.minFocusDistance = minFocus == null ? -1f : minFocus;

        return lens;
    }

    /** Writes one line per candidate plus a provisional ladder for each facing. */
    static void logInventory(List<Lens> lenses) {
        for (Lens lens : lenses) {
            RcLog.i("lens", "id=" + lens.cameraId
                    + " role=" + (lens.physical ? "physical" : "logical")
                    + (lens.physical && lens.parentLogicalId != null ? "/" + lens.parentLogicalId : "")
                    + " listed=" + (lens.publiclyListed ? "public" : "hidden")
                    + " facing=" + facingName(lens.facing)
                    + " focal=" + format(lens.physicalFocalMm) + "mm"
                    + " sensor=" + format(lens.sensorWidthMm) + "x" + format(lens.sensorHeightMm) + "mm"
                    + " equiv=" + format(lens.equivalent35mm) + "mm(" + lens.focalSource + ")"
                    + " zoom=" + lens.zoomRange
                    + " maxRec=" + lens.largestRecordSize
                    + " minFocus=" + format(lens.minFocusDistance)
                    + (lens.openable == null ? "" : " openable=" + (lens.openable ? "yes" : "no")));
        }
        for (int facing : new int[]{CameraCharacteristics.LENS_FACING_BACK, CameraCharacteristics.LENS_FACING_FRONT}) {
            List<Lens> ladder = ladder(lenses, facing);
            StringBuilder text = new StringBuilder();
            for (Lens lens : ladder) {
                if (text.length() > 0) text.append(", ");
                text.append(format(lens.equivalent35mm)).append("mm@id").append(lens.cameraId);
            }
            RcLog.i("lens", "ladder facing=" + facingName(facing) + " stages=" + ladder.size()
                    + (text.length() == 0 ? " (empty)" : " [" + text + "]"));
        }
    }

    /**
     * Builds the usable ladder for one facing: every described lens that can produce a normal
     * video stream, sorted by equivalent focal length, near-duplicates collapsed.
     *
     * <p>When the same physical lens is reachable through several ids, the one that is easiest to
     * rely on wins: a publicly listed id first, then a physical member, then a vendor-hidden id.
     */
    static List<Lens> ladder(List<Lens> lenses, int facing) {
        List<Lens> candidates = new ArrayList<>();
        for (Lens lens : lenses) {
            if (lens.facing != facing) continue;
            if (!lens.describedOk) continue;
            if (lens.equivalent35mm <= 0f) continue;      // R-38: undeterminable focal length
            if (lens.largestRecordSize == null) continue; // R-39: cannot produce a normal stream
            candidates.add(lens);
        }
        candidates.sort((a, b) -> {
            int byFocal = Float.compare(a.equivalent35mm, b.equivalent35mm);
            if (byFocal != 0) return byFocal;
            return Integer.compare(entryRank(a), entryRank(b));
        });

        List<Lens> ladder = new ArrayList<>();
        for (Lens lens : candidates) {
            Lens last = ladder.isEmpty() ? null : ladder.get(ladder.size() - 1);
            if (last != null && Math.abs(lens.equivalent35mm - last.equivalent35mm)
                    / last.equivalent35mm < SAME_LENS_RATIO) {
                // Same lens through another id. The sort put the preferred entry first already.
                continue;
            }
            ladder.add(lens);
        }
        return ladder;
    }

    /** Lower is preferred when two ids expose the same physical lens. */
    private static int entryRank(Lens lens) {
        if (lens.publiclyListed && !lens.physical) return 0;
        if (lens.physical) return 1;
        return 2;
    }

    /**
     * Tries to open each candidate id, one at a time, recording whether the platform allows it.
     * This is what separates "the HAL knows about this lens" from "an app may actually use it".
     */
    static void probeOpenable(CameraManager manager, List<Lens> lenses, Runnable onFinished) {
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(collectCandidateIds(lenses)));
        Handler handler = new Handler(Looper.getMainLooper());
        probeNext(manager, ids, 0, handler, onFinished);
    }

    private static List<String> collectCandidateIds(List<Lens> lenses) {
        // Anything the public list already returned is openable by definition. Everything else
        // — physical members and vendor-hidden ids alike — has to be tried before it can be used.
        List<String> ids = new ArrayList<>();
        for (Lens lens : lenses) if (lens.describedOk && !lens.publiclyListed) ids.add(lens.cameraId);
        return ids;
    }

    private static void probeNext(CameraManager manager, List<String> ids, int index,
                                  Handler handler, Runnable onFinished) {
        if (index >= ids.size()) {
            RcLog.i("lens", "probe complete, candidates=" + ids.size());
            onFinished.run();
            return;
        }
        final String id = ids.get(index);
        final boolean[] settled = {false};
        Runnable advance = () -> {
            if (settled[0]) return;
            settled[0] = true;
            handler.postDelayed(() -> probeNext(manager, ids, index + 1, handler, onFinished), 120);
        };

        CameraDevice.StateCallback callback = new CameraDevice.StateCallback() {
            @Override public void onOpened(CameraDevice device) {
                if (settled[0]) { device.close(); return; }
                settled[0] = true;
                RcLog.i("lens", "probe id=" + id + " openable=yes");
                device.close();
                handler.postDelayed(() -> probeNext(manager, ids, index + 1, handler, onFinished), 120);
            }
            @Override public void onDisconnected(CameraDevice device) {
                device.close();
                if (settled[0]) return;
                settled[0] = true;
                RcLog.i("lens", "probe id=" + id + " openable=no reason=disconnected");
                handler.postDelayed(() -> probeNext(manager, ids, index + 1, handler, onFinished), 120);
            }
            @Override public void onError(CameraDevice device, int error) {
                device.close();
                if (settled[0]) return;
                settled[0] = true;
                RcLog.i("lens", "probe id=" + id + " openable=no reason=error" + error);
                handler.postDelayed(() -> probeNext(manager, ids, index + 1, handler, onFinished), 120);
            }
        };

        try {
            manager.openCamera(id, callback, handler);
            // Some HALs never call back for an id they refuse; do not stall the whole probe.
            handler.postDelayed(() -> {
                if (settled[0]) return;
                settled[0] = true;
                RcLog.i("lens", "probe id=" + id + " openable=no reason=timeout");
                probeNext(manager, ids, index + 1, handler, onFinished);
            }, 800);
        } catch (Exception error) {
            RcLog.i("lens", "probe id=" + id + " openable=no reason=" + error.getClass().getSimpleName());
            advance.run();
        }
    }

    private static String facingName(int facing) {
        if (facing == CameraCharacteristics.LENS_FACING_BACK) return "back";
        if (facing == CameraCharacteristics.LENS_FACING_FRONT) return "front";
        if (facing == CameraCharacteristics.LENS_FACING_EXTERNAL) return "external";
        return "unknown";
    }

    private static String format(float value) {
        if (value < 0f) return "n/a";
        return String.format(java.util.Locale.US, "%.2f", value);
    }
}
