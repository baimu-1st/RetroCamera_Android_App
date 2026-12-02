package com.retrocamera.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.DynamicRangeProfiles;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Handler;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Range;
import android.util.Rational;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class CaptureEngine {
    interface Listener { void onError(String message); void onSaved(Uri uri); void onDiscarded(); void onAudioUnavailable(); void onCameraReady(); void onSettingsAdjusted(String message); }
    private final Context context;
    private final CameraManager manager;
    private final TextureView preview;
    private final AppSettings settings;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private CameraDevice camera;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    private Surface previewSurface, encoderSurface;
    private MirrorEncoderInput mirrorInput;
    private MediaCodec videoCodec, audioCodec;
    private AudioRecord audioRecord;
    private Thread videoThread, audioThread;
    private volatile boolean running;
    private RollingSamples samples;
    private String cameraId;
    private CameraCharacteristics characteristics;
    private boolean front, torch;
    private float zoom = 1f;
    private float exposureEv;
    private int appliedExposureIndex;
    private int observedExposureIndex=Integer.MIN_VALUE;
    private int observedAeState=-1;
    private long exposureStepAtMs;
    private boolean exposureRampScheduled;
    /** Set when the ruler moved down far enough that the HAL's gain will not follow. */
    private boolean exposureDropped;
    private long lastExposureRebuildMs;
    private int stabilizationResultGeneration=-1;
    private int stabilizationResultFrames;
    private Size size = new Size(1920, 1080);
    private int fps = 30;
    private int orientationHint;
    private boolean interrupted;
    private boolean audioSilenced;
    private long lastZoomLogMs;
    private long lastAeLogMs;
    private volatile long lastIso=-1;
    private volatile long lastExposureNs=-1;
    /** Which physical lens the logical camera is currently streaming from, as reported by the HAL. */
    private volatile String lastActivePhysicalId="-";
    // Camera vendors may timestamp encoded frames against either elapsedRealtime or nanoTime.
    // Choose the matching clock from the first encoded frame so AAC uses the same timebase.
    private volatile int videoClockMode;
    private volatile long videoClockOffsetUs;
    private final CameraCaptureSession.CaptureCallback exposureResults=new CameraCaptureSession.CaptureCallback() {
        @Override public void onCaptureCompleted(CameraCaptureSession source,CaptureRequest captureRequest,TotalCaptureResult result) {
            if(source!=session) return;
            Integer iso=result.get(CaptureResult.SENSOR_SENSITIVITY);
            Long exposureNs=result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            if(iso!=null) lastIso=iso;
            if(exposureNs!=null) lastExposureNs=exposureNs;
            String activePhysical = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
            if(activePhysical!=null) lastActivePhysicalId=activePhysical;
            // Sampling the metering result tells us whether a dim preview comes from AE
            // choosing a low exposure or from the tone curve crushing the midtones.
            if(SystemClock.elapsedRealtime()-lastAeLogMs>=2000) {
                lastAeLogMs=SystemClock.elapsedRealtime();
                RcLog.i("ae","iso="+result.get(CaptureResult.SENSOR_SENSITIVITY)
                        +" exposureNs="+result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                        +" state="+result.get(CaptureResult.CONTROL_AE_STATE)
                        +" evIndex="+result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION)
                        +" boost="+result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)
                        +" zoom="+zoom+" physical="+lastActivePhysicalId
                        +" tone="+result.get(CaptureResult.TONEMAP_MODE));
            }
            if(stabilizationResultGeneration!=sessionGeneration) {
                stabilizationResultFrames++;
                Integer actual=result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE);
                int wanted=stabilizationMode();
                if(actual!=null && (actual==wanted || stabilizationResultFrames>=30)) {
                    stabilizationResultGeneration=sessionGeneration;
                    RcLog.i("stabilization","requested="+wanted+" actual="+actual+" size="+size+" fps="+fps);
                    RcLog.i("image","tone="+result.get(CaptureResult.TONEMAP_MODE)
                            +" noise="+result.get(CaptureResult.NOISE_REDUCTION_MODE)
                            +" edge="+result.get(CaptureResult.EDGE_MODE)
                            +" shading="+result.get(CaptureResult.SHADING_MODE));
                }
            }
            if(!exposureRampScheduled && targetExposureIndex()==appliedExposureIndex) return;
            Integer index=result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION);
            if(index==null || index!=appliedExposureIndex) return;
            observedExposureIndex=index;
            Integer state=result.get(CaptureResult.CONTROL_AE_STATE);
            observedAeState=state==null?-1:state;
            if(exposureSettled() && targetExposureIndex()!=appliedExposureIndex) scheduleExposureRamp(0);
        }
    };
    private final Runnable syncFrame = new Runnable() {
        @Override public void run() {
            if (!running || videoCodec == null) return;
            try {
                Bundle request = new Bundle();
                request.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                videoCodec.setParameters(request);
            } catch (Exception error) { RcLog.e("encoder", "keyframe request failed", error); }
            main.postDelayed(this, 1000);
        }
    };
    private int openGeneration;
    private int sessionGeneration;
    private boolean opening;
    private boolean reopenAfterSave;
    private boolean lensDiagnosticsDone;
    private List<LensCatalog.Lens> catalog;
    private List<LensCatalog.Lens> ladder = new ArrayList<>();
    private float ladderBase;
    private LensCatalog.Lens activeLens;
    /** A lens is switched in slightly before its native field of view is actually reached. */
    private static final float LENS_SWITCH_RATIO = 0.9f;
    /** Digital zoom ceiling offered to the user, whatever the sensor claims it can do. */
    private static final float MAX_GLOBAL_ZOOM = 15f;
    /** Minimum gap between two lens swaps, so dragging across a boundary cannot thrash sessions. */
    private static final long LENS_SWITCH_INTERVAL_MS = 700;
    /** Lenses that opened but then failed to deliver frames are not tried again this run. */
    private final java.util.Set<String> failedLensIds = new java.util.HashSet<>();
    private long lastLensSwitchMs;

    CaptureEngine(Context context, TextureView preview, AppSettings settings, Listener listener) {
        this.context = context; this.preview = preview; this.settings = settings; this.listener = listener;
        manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
    }

    boolean isFront() { return front; }
    boolean isCameraOpen() { return camera != null; }
    boolean isCameraReady() { return camera != null && session != null; }
    void ensureOpen(boolean frontRequested) { if (!opening && camera == null) open(frontRequested); }
    boolean hasTorch() { Boolean value = characteristics == null ? false : characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE); return !front && Boolean.TRUE.equals(value); }
    boolean torchOn() { return torch && hasTorch(); }
    float zoom() { return zoom; }
    float exposureEv() { return exposureEv; }
    private float exposureStepEv() {
        Rational step=characteristics==null?null:characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
        return step==null?0f:step.floatValue();
    }
    private Range<Integer> exposureRange() { return characteristics==null?null:characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE); }
    boolean exposureAvailable() { Range<Integer> range=exposureRange(); return range!=null && range.getLower()<0 && range.getUpper()>0 && exposureStepEv()>0f; }
    boolean exposureSettling() { return targetExposureIndex()!=appliedExposureIndex || exposureStepAtMs!=0 && !exposureSettled() && SystemClock.elapsedRealtime()-exposureStepAtMs<240; }

    // This HAL treats metering compensation as a two-state switch, not as a scale: a
    // compensation of exactly 0 drops the sensor to a far lower gain than any non-zero value
    // does. Measured at a fixed 20ms exposure on an 2210132C: index 0 -> ISO 1012,
    // index -1 -> ISO 3226. Only that single value is broken; every other index still
    // responds monotonically, which is what makes the ruler usable again.
    //
    // A whole-ruler offset does not work (it just moves the dead value to the next stop down),
    // and neither do the other brightness paths on this device: a custom TONEMAP curve is
    // reported back but never applied, and POST_RAW_SENSITIVITY_BOOST is reallocated between
    // ISO and digital gain by the HAL so total gain stays constant.
    //
    // The fix is to skip index 0 entirely: non-negative stops shift one step up, negative stops
    // stay put. The sequence stays strictly increasing (-2, -1, 1, 2, 3, ...) with a single
    // two-step gap where the broken value used to be.
    private int targetExposureIndex() {
        int base=exposureIndex(exposureEv);
        int index = base >= 0 ? base + 1 : base;
        Range<Integer> range=exposureRange();
        return range==null?index:Math.max(range.getLower(),Math.min(range.getUpper(),index));
    }
    float minExposureEv() { Range<Integer> range=exposureRange(); return range==null?0f:range.getLower()*exposureStepEv(); }
    float maxExposureEv() { Range<Integer> range=exposureRange(); return range==null?0f:range.getUpper()*exposureStepEv(); }
    private int exposureIndex(float ev) {
        Range<Integer> range=exposureRange(); float step=exposureStepEv();
        return range==null || step<=0f?0:Math.max(range.getLower(),Math.min(range.getUpper(),Math.round(ev/step)));
    }
    private boolean exposureSettled() {
        return observedExposureIndex==appliedExposureIndex && (observedAeState==CaptureResult.CONTROL_AE_STATE_CONVERGED
                || observedAeState==CaptureResult.CONTROL_AE_STATE_LOCKED
                || observedAeState==CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED);
    }
    long cachedDurationUs() { return samples == null ? 0 : samples.cachedDurationUs(); }
    private float hardwareMinZoom() { if (characteristics == null || android.os.Build.VERSION.SDK_INT < 30) return 1f; Range<Float> r = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE); return r == null ? 1f : r.getLower(); }
    private String minFrameDurationUs(int width,int height) {
        try {
            android.hardware.camera2.params.StreamConfigurationMap map=characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) return "n/a";
            long ns = map.getOutputMinFrameDuration(MediaCodec.class, new Size(width,height));
            return ns <= 0 ? "n/a" : String.valueOf(ns);
        } catch (RuntimeException error) { return "n/a"; }
    }
    float minZoom() {
        float hardware=hardwareMinZoom(); return !front && hardware<=.75f ? .6f : hardware;
    }
    float hardwareMaxZoom() { if (characteristics == null) return 1f; Range<Float> r = android.os.Build.VERSION.SDK_INT < 30 ? null : characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE); if (r != null) return r.getUpper(); Float z = characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM); return z == null ? 1f : z; }
    float maxZoom() {
        float hardware=hardwareMaxZoom(); return !front && !settings.hdr() && hardware>=10f ? 15f : Math.min(15f,hardware);
    }
    private float cameraZoomRatio() {
        float hardwareMin=hardwareMinZoom();
        if (!front && hardwareMin>.6f && hardwareMin<=.75f && zoom<1f)
            return hardwareMin+(zoom-.6f)*(1f-hardwareMin)/.4f;
        return Math.max(hardwareMin, Math.min(zoom, hardwareMaxZoom()));
    }

    /** Builds the diagnostic ladder and picks the camera that will actually be opened. */
    private void prepareLadder() {
        if (catalog == null) catalog = LensCatalog.inspect(manager);
        int facing = front ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
        ladder = LensCatalog.ladder(catalog, facing);
        ladderBase = 0f;
        if (!ladder.isEmpty())
            ladderBase = ladder.size() >= 2 ? ladder.get(1).equivalent35mm : ladder.get(0).equivalent35mm;
        StringBuilder text = new StringBuilder();
        for (LensCatalog.Lens lens : ladder) {
            if (text.length() > 0) text.append(", ");
            text.append(formatMm(lens.equivalent35mm)).append("mm@id").append(lens.cameraId);
        }
        RcLog.i("lens", "ladder stages=" + ladder.size() + (text.length() == 0 ? " (empty)" : " [" + text + "]"));
    }

    private static String formatMm(float value) {
        return String.format(java.util.Locale.US, "%.1f", value);
    }

    /**
     * The camera actually opened. A logical camera driving several physical lenses is preferred:
     * vendor HALs generally only allow streaming through the logical camera, and pick the physical
     * lens themselves as the zoom ratio changes. Opening a physical lens directly can succeed for a
     * single frame and then die — measured on 2210132C, id=4 reports a session then device error 4 —
     * so physical entries are only a last resort.
     */
    private LensCatalog.Lens primaryLens() {
        if (catalog == null) return null;
        int facing = front ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
        LensCatalog.Lens best = null;
        for (LensCatalog.Lens lens : catalog) {
            if (lens.physical) continue;
            if (lens.facing != facing) continue;
            if (!lens.describedOk || lens.largestRecordSize == null) continue;
            if (failedLensIds.contains(lens.cameraId)) continue;
            if (best == null
                    || lens.physicalCount > best.physicalCount
                    || (lens.physicalCount == best.physicalCount && lens.publiclyListed && !best.publiclyListed)) {
                best = lens;
            }
        }
        return best;
    }

    private void openLensSelection() { }
    boolean stabilizationAvailable() { int[] modes=characteristics==null?null:characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES); return modes!=null && Arrays.stream(modes).anyMatch(m -> m==CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON || android.os.Build.VERSION.SDK_INT>=33 && m==CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION); }
    boolean previewStabilizationAvailable() { int[] modes=characteristics==null?null:characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES); return android.os.Build.VERSION.SDK_INT>=33 && modes!=null && Arrays.stream(modes).anyMatch(m -> m==CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION); }
    private int stabilizationMode() {
        if(!settings.stabilization()) return CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF;
        if(android.os.Build.VERSION.SDK_INT>=33 && previewStabilizationAvailable()) return CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION;
        return stabilizationAvailable()?CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON:CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF;
    }
    Size previewSize() { return size; }
    int sensorOrientation() { Integer value = characteristics == null ? null : characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION); return value == null ? 90 : value; }
    String qualityLabel() { return (size.getWidth() >= 3840 ? "4K" : size.getWidth() >= 2560 ? "2K" : "1080p") + " / " + fps + "fps"; }
    boolean hdrAvailable() { return hdrAvailable(size,fps); }

    private boolean hdrAvailable(Size dimension,int rate) {
        if (android.os.Build.VERSION.SDK_INT < 33 || characteristics == null || findVideoEncoder(true,dimension,rate,true)==null) return false;
        int[] capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        boolean tenBitCamera = capabilities != null && Arrays.stream(capabilities).anyMatch(c -> c == CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT);
        DynamicRangeProfiles profiles = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES);
        if (!tenBitCamera || profiles == null || !profiles.getSupportedProfiles().contains(DynamicRangeProfiles.HLG10)) return false;
        return true;
    }

    @SuppressLint("MissingPermission")
    void open(boolean frontRequested) {
        // One-off inventory of every reachable camera. Runs once per process, before the real
        // camera is opened, because probing a physical lens needs exclusive access. Its only
        // effect on capture is a slightly later first frame; the results are logged so the real
        // id-to-focal-length mapping can be confirmed before the zoom ladder relies on it.
        if (!lensDiagnosticsDone) {
            lensDiagnosticsDone = true;
            opening = true;
            try { closeCamera(); }
            catch (Exception error) { RcLog.w("camera", "close before lens diagnostics failed: " + error.getClass().getSimpleName()); }
            List<LensCatalog.Lens> lenses = LensCatalog.inspect(manager);
            LensCatalog.logInventory(lenses);
            LensCatalog.probeOpenable(manager, lenses, () -> main.post(() -> {
                RcLog.i("lens", "diagnostics complete");
                opening = false;
                openInternal(frontRequested);
            }));
            return;
        }
        openInternal(frontRequested);
    }

    @SuppressLint("MissingPermission")
    private void openInternal(boolean frontRequested) {
        try {
            closeCamera();
            front = frontRequested; cameraId = null;
            settings.activeCamera(front);
            prepareLadder();
            LensCatalog.Lens target = primaryLens();
            if (target != null) {
                cameraId = target.cameraId;
                characteristics = manager.getCameraCharacteristics(cameraId);
                activeLens = target;
                RcLog.i("lens", "capture id=" + cameraId + " equiv=" + formatMm(target.equivalent35mm)
                        + "mm physical=" + target.physicalCount + " zoom=" + zoom + "x");
            } else {
                // Ladder unavailable: fall back to the first camera of the requested facing.
                for (String id : manager.getCameraIdList()) {
                    CameraCharacteristics c = manager.getCameraCharacteristics(id);
                    Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                    if (facing != null && facing == (front ? CameraCharacteristics.LENS_FACING_FRONT
                            : CameraCharacteristics.LENS_FACING_BACK)) {
                        cameraId = id; characteristics = c; break;
                    }
                }
                activeLens = null;
                RcLog.w("lens", "no usable ladder; fallback id=" + cameraId);
            }
            if (cameraId == null) throw new IllegalStateException("Requested camera unavailable");
            // What the platform actually offers for frame rate, so a 60fps request can be checked
            // against reality instead of assumed.
            Range<Integer>[] declaredRanges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            RcLog.i("capability", "fpsRanges=" + Arrays.toString(declaredRanges)
                    + " minFrameNs1080=" + minFrameDurationUs(1920,1080)
                    + " minFrameNs4k=" + minFrameDurationUs(3840,2160));
            chooseQuality();
            RcLog.i("capability","available qualities="+Arrays.toString(availableQualities()));
            zoom = Math.max(minZoom(), Math.min(maxZoom(), zoom));
            exposureEv = Math.max(minExposureEv(), Math.min(maxExposureEv(), exposureEv));
            appliedExposureIndex=targetExposureIndex();
            observedExposureIndex=Integer.MIN_VALUE; exposureStepAtMs=0;
            final int generation = ++openGeneration;
            opening = true;
            RcLog.i("camera", "opening id=" + cameraId + " front=" + front + " size=" + size + " fps=" + fps + " zoom=" + zoom + " hdr=" + settings.hdr() + " hevc=" + settings.hevc());
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice device) { if(generation!=openGeneration) { device.close(); return; } opening = false; camera = device; createSession(); }
                @Override public void onDisconnected(CameraDevice device) { device.close(); if(generation!=openGeneration) return; opening=false; RcLog.w("camera", "disconnected " + cameraId); camera = null; if (retryWithoutActiveLens()) return; interrupt("相机被其他应用占用"); }
                @Override public void onError(CameraDevice device, int error) { device.close(); if(generation!=openGeneration) return; opening=false; RcLog.e("camera", "device error=" + error, null); camera = null; if (retryWithoutActiveLens()) return; interrupt("相机发生错误（" + error + "）"); }
            }, main);
        } catch (Exception error) { opening=false; RcLog.e("camera", "open failed", error); if (retryWithoutActiveLens()) return; listener.onError("无法打开相机：" + error.getMessage()); }
    }

    /**
     * A lens can open and then die moments later — some vendor HALs allow standalone access to a
     * lens that is not meant to deliver streams on its own. Blacklist it and continue on another
     * stage rather than leaving a dead preview (R-35).
     */
    private boolean retryWithoutActiveLens() {
        if (activeLens == null || ladder.size() < 2) return false;
        if (!failedLensIds.add(activeLens.cameraId)) return false;
        RcLog.w("lens", "lens id=" + activeLens.cameraId + " (" + activeLens.equivalent35mm
                + "mm) failed to deliver frames; blacklisting for this run");
        zoom = Math.max(minZoom(), Math.min(maxZoom(), 1f));
        if (primaryLens() == null) return false;
        main.postDelayed(() -> open(front), 200);
        return true;
    }

    private void chooseQuality() {
        String q = settings.quality();
        fps = q.endsWith("60") ? 60 : 30;
        size = qualitySize(q);
        android.hardware.camera2.params.StreamConfigurationMap map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map == null ? null : map.getOutputSizes(MediaCodec.class);
        boolean supported = sizes != null && Arrays.asList(sizes).contains(size);
        if (!supported || map.getOutputMinFrameDuration(MediaCodec.class, size) > 1_000_000_000L / fps || !supportsFps(fps)) {
            RcLog.w("capability", "unsupported saved quality " + q + "; falling back to 1080p30");
            size = new Size(1920,1080); fps = 30; settings.quality("1080p30");
        }
        if (!encoderSupports(settings.hevc(), size, fps)) {
            if (settings.hevc() && encoderSupports(false, size, fps)) { settings.hevc(false); RcLog.w("capability", "H.265 unavailable for selected quality; use H.264"); }
            else RcLog.w("capability", "no known hardware encoder for " + size + "@" + fps);
        }
        if (settings.hdr() && !hdrAvailable(size,fps)) {
            settings.hdr(false);
            listener.onSettingsAdjusted("当前镜头或画质不支持 HDR，已关闭 HDR");
            RcLog.w("capability","saved HDR setting unavailable; disabled");
        }
        if (front && settings.mirrorOutput() && settings.hdr()) {
            settings.hdr(false);
            listener.onSettingsAdjusted("前置镜像成片暂不支持 HDR，已关闭 HDR");
        }
    }

    boolean encoderSupports(boolean hevc, Size dimension, int rate) {
        return findVideoEncoder(hevc,dimension,rate,false)!=null;
    }

    private String findVideoEncoder(boolean hevc, Size dimension, int rate, boolean tenBit) {
        String mime = hevc ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
        String softwareFallback=null;
        for (MediaCodecInfo codec : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!codec.isEncoder()) continue;
            for (String type : codec.getSupportedTypes()) {
                if (!type.equalsIgnoreCase(mime)) continue;
                try {
                    MediaCodecInfo.CodecCapabilities capabilities=codec.getCapabilitiesForType(type);
                    MediaCodecInfo.VideoCapabilities caps = capabilities.getVideoCapabilities();
                    if (!caps.areSizeAndRateSupported(dimension.getWidth(), dimension.getHeight(), rate)) continue;
                    if (tenBit && !Arrays.stream(capabilities.profileLevels).anyMatch(p -> p.profile==MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)) continue;
                    if (codec.isHardwareAccelerated()) return codec.getName();
                    if (!tenBit && softwareFallback==null) softwareFallback=codec.getName();
                } catch (Exception error) { RcLog.e("capability", "encoder query " + codec.getName(), error); }
            }
        }
        return dimension.getWidth()<=1920 && rate<=30 ? softwareFallback : null;
    }

    private boolean supportsFps(int rate) {
        Range<Integer>[] ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null) return rate == 30;
        for (Range<Integer> range : ranges) if (range.contains(rate)) return true;
        return false;
    }

    private Size qualitySize(String quality) {
        if(quality.startsWith("4K")) return new Size(3840,2160);
        if(quality.startsWith("2K")) return new Size(2560,1440);
        return new Size(1920,1080);
    }

    String[] cameraQualities() {
        if(characteristics==null) return new String[]{"1080p30"};
        java.util.ArrayList<String> list=new java.util.ArrayList<>();
        android.hardware.camera2.params.StreamConfigurationMap map=characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if(map==null) return new String[]{"1080p30"};
        Size[] sizes=map.getOutputSizes(MediaCodec.class);
        for(String q:new String[]{"1080p30","1080p60","2K30","2K60","4K30","4K60"}) {
            Size candidate=qualitySize(q);
            int rate=q.endsWith("60")?60:30;
            if(sizes!=null && Arrays.asList(sizes).contains(candidate)
                    && map.getOutputMinFrameDuration(MediaCodec.class,candidate)<=1_000_000_000L/rate
                    && supportsFps(rate)) list.add(q);
        }
        return list.toArray(new String[0]);
    }

    String[] availableQualities() {
        if (characteristics == null) return new String[]{"1080p30"};
        java.util.ArrayList<String> list = new java.util.ArrayList<>();
        android.hardware.camera2.params.StreamConfigurationMap map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map != null) for (String q : new String[]{"1080p30", "1080p60", "2K30", "2K60", "4K30", "4K60"}) {
            Size candidate = qualitySize(q);
            int rate = q.endsWith("60") ? 60 : 30;
            Size[] sizes = map.getOutputSizes(MediaCodec.class);
            boolean cameraSize=sizes != null && Arrays.asList(sizes).contains(candidate);
            long minDuration=cameraSize?map.getOutputMinFrameDuration(MediaCodec.class,candidate):-1;
            boolean cameraRate=cameraSize && minDuration<=1_000_000_000L/rate && supportsFps(rate);
            boolean encoder=cameraRate && encoderSupports(settings.hevc(),candidate,rate);
            boolean hdr=encoder && (!settings.hdr() || hdrAvailable(candidate,rate));
            RcLog.i("capability","quality="+q+" camera="+cameraSize+" minFrameNs="+minDuration+" fpsRange="+supportsFps(rate)+" encoder="+encoder+" hdr="+hdr);
            if(hdr) list.add(q);
        }
        return list.toArray(new String[0]);
    }

    private void createSession() {
        if (camera == null || !preview.isAvailable()) return;
        try {
            final int generation = ++sessionGeneration;
            stabilizationResultFrames=0;
            if (session != null) { session.close(); session = null; }
            if (previewSurface != null) previewSurface.release();
            SurfaceTexture texture = preview.getSurfaceTexture();
            texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
            previewSurface = new Surface(texture);
            java.util.ArrayList<Surface> outputs = new java.util.ArrayList<>(); outputs.add(previewSurface);
            Surface recordingInput=mirrorInput==null?encoderSurface:mirrorInput.inputSurface();
            if (recordingInput != null) outputs.add(recordingInput);
            request = camera.createCaptureRequest(encoderSurface == null ? CameraDevice.TEMPLATE_PREVIEW : CameraDevice.TEMPLATE_RECORD);
            request.addTarget(previewSurface);
            if (recordingInput != null) request.addTarget(recordingInput);
            applyRequest();
            CameraCaptureSession.StateCallback callback = new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) { if (generation!=sessionGeneration) { s.close(); return; } session = s; submit(); if(targetExposureIndex()!=appliedExposureIndex) scheduleExposureRamp(0); RcLog.i("camera", "session ready recording=" + (encoderSurface != null)); listener.onCameraReady(); }
                @Override public void onConfigureFailed(CameraCaptureSession s) { s.close(); if (generation!=sessionGeneration) return; RcLog.w("camera", "session configuration failed"); downgradeFailedRecordingConfig(); interrupt("相机不支持当前录制组合"); }
            };
            if (android.os.Build.VERSION.SDK_INT >= 33 && encoderSurface != null && settings.hdr()) {
                java.util.ArrayList<OutputConfiguration> configurations = new java.util.ArrayList<>();
                for (Surface output : outputs) {
                    OutputConfiguration configuration = new OutputConfiguration(output);
                    configuration.setDynamicRangeProfile(DynamicRangeProfiles.HLG10);
                    configurations.add(configuration);
                }
                camera.createCaptureSessionByOutputConfigurations(configurations,callback,main);
                RcLog.i("camera","HLG10 session requested");
            } else camera.createCaptureSession(outputs, callback, main);
        } catch (Exception error) { RcLog.e("camera", "session setup failed", error); downgradeFailedRecordingConfig(); interrupt("相机配置失败"); }
    }

    private void downgradeFailedRecordingConfig() {
        if (encoderSurface==null) return;
        String previous=settings.quality();
        boolean changed=settings.hdr() || settings.hevc() || settings.mirrorOutput() && front || !previous.equals("1080p30");
        settings.hdr(false); settings.hevc(false);
        if (front) settings.mirrorOutput(false);
        settings.quality("1080p30");
        if (changed) { reopenAfterSave=true; listener.onSettingsAdjusted("当前录制组合不可用，已切回 1080p/30fps 标准视频"); }
    }

    private void applyRequest() {
        if (request == null) return;
        request.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        applyToneMap(request);
        int[] noiseModes=characteristics.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
        if(fps<=30 && modeAvailable(noiseModes,CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY))
            request.set(CaptureRequest.NOISE_REDUCTION_MODE,CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
        // Sharpening is the one post-processing stage that was left on the template default
        // (EDGE_MODE_FAST). Under low light the high-quality denoiser above already softens
        // fine texture, so pairing it with fast edge enhancement produced a noticeably flat
        // image compared with the stock camera. Ask for high-quality sharpening as well.
        int[] edgeModes=characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
        if(fps<=30 && modeAvailable(edgeModes,CaptureRequest.EDGE_MODE_HIGH_QUALITY))
            request.set(CaptureRequest.EDGE_MODE,CaptureRequest.EDGE_MODE_HIGH_QUALITY);
        int[] shadingModes=characteristics.get(CameraCharacteristics.SHADING_AVAILABLE_MODES);
        if(fps<=30 && modeAvailable(shadingModes,CaptureRequest.SHADING_MODE_HIGH_QUALITY))
            request.set(CaptureRequest.SHADING_MODE,CaptureRequest.SHADING_MODE_HIGH_QUALITY);
        request.set(CaptureRequest.CONTROL_AF_MODE, settings.dynamicFocus()
                ? CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                : CaptureRequest.CONTROL_AF_MODE_AUTO);
        Range<Integer>[] ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        Range<Integer> selected = null;
        if (ranges != null) for (Range<Integer> candidate : ranges) if (candidate.contains(fps) && (selected == null || candidate.getLower() > selected.getLower())) selected = candidate;
        if (selected != null) request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, selected);
        request.set(CaptureRequest.FLASH_MODE, torch && hasTorch() ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
        if (exposureStepEv()>0f && exposureRange()!=null) {
            request.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,appliedExposureIndex);
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            request.set(CaptureRequest.CONTROL_ZOOM_RATIO, Math.max(hardwareMinZoom(),Math.min(cameraZoomRatio(),hardwareMaxZoom())));
        } else {
            Rect sensor = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (sensor != null) {
                int w = (int)(sensor.width() / zoom), h = (int)(sensor.height() / zoom);
                int x = sensor.centerX() - w/2, y = sensor.centerY() - h/2;
                request.set(CaptureRequest.SCALER_CROP_REGION, new Rect(x,y,x+w,y+h));
            }
        }
        request.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, stabilizationMode());
    }

    private     void submit() {
        if (session == null || request == null) return;
        try { session.setRepeatingRequest(request.build(), exposureResults, main); }
        catch (Exception error) { RcLog.e("camera", "repeating request failed", error); interrupt("相机取景中断"); }
    }

    /**
     * Forces the AE to re-run metering at the current compensation. Used because this HAL's AE
     * tracks compensation upwards but keeps a stale, much higher gain when it arrives from above.
     */
    /**
     * Rebuilds the capture session so AE starts from a clean state. Needed because this HAL keeps
     * a stale, much higher gain when metering compensation moves down: an identical request gives
     * ISO 1673 arriving from above but 721 arriving from below, and neither re-submitting nor a
     * precapture trigger makes it fall back.
     */
    private final Runnable exposureRebuild=() -> {
        exposureDropped=false;
        if(opening || session==null) return;
        if(SystemClock.elapsedRealtime()-lastExposureRebuildMs<1200) return;
        lastExposureRebuildMs=SystemClock.elapsedRealtime();
        RcLog.i("exposure","rebuilding session to reset AE (iso was "+lastIso+")");
        open(front);
    };

    /**
     * EDGE / NOISE_REDUCTION / SHADING all use 0 as their OFF constant, and a device that
     * supports every mode of the enum is allowed to advertise only [OFF]. TONEMAP does not
     * follow this rule (its 0 is CONTRAST_CURVE), so it keeps the explicit check above.
     */
    private static boolean modeAvailable(int[] advertised,int wanted) {
        if(advertised==null) return false;
        for(int mode:advertised) if(mode==wanted || mode==0) return true;
        return false;
    }

    // TONEMAP_MODE_HIGH_QUALITY compresses midtones to protect highlights, which reads flat
    // next to the stock camera and adds latency a 30fps recording path cannot afford.
    // A custom CONTRAST_CURVE was tried as well: the HAL reports the mode back but the image
    // does not change, so the curve is not actually applied on this device.
    private void applyToneMap(CaptureRequest.Builder target) {
        int[] toneModes = characteristics.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES);
        if (toneModes == null) return;
        if (supportsToneMode(toneModes, CaptureRequest.TONEMAP_MODE_FAST))
            target.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_FAST);
    }

    private static boolean supportsToneMode(int[] modes,int wanted) {
        for(int mode:modes) if(mode==wanted) return true;
        return false;
    }

    void zoomTo(float value) {
        float next = Math.max(minZoom(), Math.min(maxZoom(), value));
        if (Math.abs(next-zoom)<.0005f) return;
        zoom = next;
        // Zoom is purely a zoom-ratio change on the active camera. The physical lens is chosen by
        // the HAL inside the logical camera, so no session rebuild happens here and dragging never
        // stalls the preview. During capture the ratio is simply held (R-31).
        if(mirrorInput!=null) mirrorInput.setExtraZoom(zoom/Math.max(1f,hardwareMaxZoom()));
        applyRequest(); submit();
        long now=SystemClock.elapsedRealtime();
        if(now-lastZoomLogMs>=250 || Math.abs(zoom-minZoom())<.001f || Math.abs(zoom-maxZoom())<.001f) {
            logZoom(); lastZoomLogMs=now;
        }
    }
    void logZoom() { RcLog.i("zoom","display="+zoom+" camera="+cameraZoomRatio()
            +" cameraId="+(activeLens==null?"-":activeLens.cameraId)
            +" activePhysical="+lastActivePhysicalId); }
    void setExposureEv(float value) {
        if (!exposureAvailable() || request==null) return;
        int step=exposureIndex(value);
        float selected=step*exposureStepEv();
        if (Math.abs(selected-exposureEv)<.001f) return;
        exposureEv=selected;
        // A meaningful move down leaves the sensor on a gain the HAL will not give back.
        // Two stops is the normal working range and does not trigger it; three or more does.
        if (appliedExposureIndex - targetExposureIndex() >= 3) exposureDropped=true;
        scheduleExposureRamp(0);
    }
    private void scheduleExposureRamp(long delayMs) {
        if(exposureRampScheduled) return;
        exposureRampScheduled=true;
        main.postDelayed(exposureRamp,delayMs);
    }
    private final Runnable exposureRamp=() -> {
        exposureRampScheduled=false;
        if(session==null || request==null) return;
        int target=targetExposureIndex();
        if(target==appliedExposureIndex) {
            // This HAL's AE follows metering compensation upwards but keeps a stale, much higher
            // gain when it arrives from above: the same request yields ISO 1698 coming down and
            // 721 coming up. Neither a re-submit nor a precapture trigger makes it fall back, so
            // the session has to be rebuilt to reset metering. Only done after a real drop, and
            // rate limited so dragging the ruler does not flicker.
            if(exposureDropped) {
                // Debounced: wait until the drag has stopped so the rebuild happens once, not on
                // every intermediate stop.
                main.removeCallbacks(exposureRebuild);
                main.postDelayed(exposureRebuild,650);
            }
            return;
        }
        long now=SystemClock.elapsedRealtime(),elapsed=now-exposureStepAtMs;
        if(exposureStepAtMs!=0 && (elapsed<90 || !exposureSettled() && elapsed<240)) {
            scheduleExposureRamp(35); return;
        }
        int difference=target-appliedExposureIndex;
        appliedExposureIndex+=Integer.signum(difference)*Math.min(2,Math.abs(difference));
        observedExposureIndex=Integer.MIN_VALUE; observedAeState=-1;
        exposureStepAtMs=now;
        applyRequest(); submit();
        scheduleExposureRamp(90);
    };
    void logExposure() { RcLog.i("exposure","uiEv="+exposureEv+" sentIndex="+appliedExposureIndex+" sentEv="+(appliedExposureIndex*exposureStepEv())+" range="+minExposureEv()+".."+maxExposureEv()); }
    void refreshCaptureControls() { stabilizationResultGeneration=-1; stabilizationResultFrames=0; applyRequest(); submit(); RcLog.i("camera", "dynamicFocus=" + settings.dynamicFocus() + " stabilizationMode=" + stabilizationMode()); }
    void toggleTorch() { if (!hasTorch()) return; torch = !torch; applyRequest(); submit(); RcLog.i("camera", "torch=" + torch); }
    void focus(float normalizedX, float normalizedY) {
        if (request == null || characteristics == null) return;
        Rect sensor = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (sensor == null) return;
        int x = sensor.left + (int)(sensor.width() * normalizedX), y = sensor.top + (int)(sensor.height() * normalizedY);
        int d = Math.max(100, sensor.width()/20);
        Rect rect = new Rect(Math.max(sensor.left,x-d), Math.max(sensor.top,y-d), Math.min(sensor.right,x+d), Math.min(sensor.bottom,y+d));
        request.set(CaptureRequest.CONTROL_AF_REGIONS, new MeteringRectangle[]{new MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX)});
        request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
        request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
        submit();
        RcLog.i("focus", "tap x=" + normalizedX + " y=" + normalizedY);
        main.postDelayed(() -> { if (request != null) { request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE); request.set(CaptureRequest.CONTROL_AF_MODE, settings.dynamicFocus() ? CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO : CaptureRequest.CONTROL_AF_MODE_AUTO); submit(); } }, 1200);
    }

    void start(int displayRotation) throws Exception {
        if (camera == null || running) throw new IllegalStateException("Camera not ready");
        orientationHint = computeOrientation(displayRotation);
        samples = new RollingSamples(context, settings.lookback(), orientationHint);
        interrupted = false;
        videoClockMode = 0;
        String mime = settings.hevc() || settings.hdr() ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
        MediaFormat format = MediaFormat.createVideoFormat(mime, size.getWidth(), size.getHeight());
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, (size.getWidth() >= 3840 ? 24_000_000 : size.getWidth() >= 2560 ? 14_000_000 : 8_000_000) * fps / 30);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        if (settings.hdr()) {
            if (!hdrAvailable(size,fps)) throw new IllegalStateException("当前设备不支持该 HDR 画质");
            format.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10);
            format.setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT2020);
            format.setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED);
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_HLG);
            RcLog.i("encoder","HLG10 HEVC Main10 configured");
        }
        String encoderName=findVideoEncoder(mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC),size,fps,settings.hdr());
        if (encoderName==null) throw new IllegalStateException("当前画质缺少可用的视频编码器");
        RcLog.i("encoder","selected="+encoderName);
        videoCodec = MediaCodec.createByCodecName(encoderName);
        try { videoCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); }
        catch (Exception error) {
            RcLog.e("encoder","configuration rejected " + encoderName,error);
            settings.hdr(false); settings.hevc(false); settings.quality("1080p30"); reopenAfterSave=true;
            listener.onSettingsAdjusted("当前编码组合不可用，已切回 1080p/30fps 标准视频");
            throw error;
        }
        encoderSurface = videoCodec.createInputSurface();
        videoCodec.start();
        if (front && settings.mirrorOutput() || !front && !settings.hdr())
            mirrorInput = new MirrorEncoderInput(encoderSurface,size.getWidth(),size.getHeight(),orientationHint,
                    front && settings.mirrorOutput(),zoom/Math.max(1f,hardwareMaxZoom()),
                    () -> main.post(() -> interrupt("视频画面处理失败")));
        running = true;
        main.postDelayed(syncFrame,1000);
        videoThread = new Thread(this::drainVideo, "rc-video-drain"); videoThread.start();
        if (settings.audio()) startAudio();
        createSession();
        RcLog.i("capture", "pre-record start " + size + "@" + fps + " mime=" + mime + " orientation=" + orientationHint);
    }

    private int computeOrientation(int displayRotation) {
        Integer sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
        int device = displayRotation * 90;
        int value = (sensor == null ? 90 : sensor);
        return front ? (value + device) % 360 : (value - device + 360) % 360;
    }

    private long videoClockNowUs() {
        if (videoClockMode == 1) return SystemClock.elapsedRealtimeNanos()/1000;
        if (videoClockMode == 2) return System.nanoTime()/1000;
        if (videoClockMode == 3) return SystemClock.elapsedRealtimeNanos()/1000 - videoClockOffsetUs;
        return -1;
    }

    void trigger() { if (samples != null) samples.trigger(videoClockNowUs()); }

    private void drainVideo() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long idleSince = -1;
        try {
            while (true) {
                int index = videoCodec.dequeueOutputBuffer(info, 100_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) samples.format(RollingSamples.VIDEO, videoCodec.getOutputFormat());
                else if (index >= 0) {
                    if (info.size > 0 && videoClockMode == 0) {
                        long elapsedUs = SystemClock.elapsedRealtimeNanos()/1000;
                        long nanoUs = System.nanoTime()/1000;
                        long elapsedDelta = Math.abs(elapsedUs-info.presentationTimeUs);
                        long nanoDelta = Math.abs(nanoUs-info.presentationTimeUs);
                        if (elapsedDelta <= nanoDelta && elapsedDelta < 2_000_000L) videoClockMode = 1;
                        else if (nanoDelta < 2_000_000L) videoClockMode = 2;
                        else { videoClockOffsetUs = elapsedUs-info.presentationTimeUs; videoClockMode = 3; }
                        RcLog.i("clock", "mode=" + videoClockMode + " elapsedDeltaUs=" + elapsedDelta + " nanoDeltaUs=" + nanoDelta + " fallbackOffsetUs=" + videoClockOffsetUs);
                    }
                    samples.add(RollingSamples.VIDEO, videoCodec.getOutputBuffer(index), info);
                    videoCodec.releaseOutputBuffer(index, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                }
                if (!running && index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (idleSince < 0) idleSince = SystemClock.elapsedRealtime();
                    if (SystemClock.elapsedRealtime()-idleSince > 4000) { RcLog.w("encoder", "video EOS timed out; salvaging available samples"); break; }
                } else if (index >= 0) idleSince = -1;
            }
        } catch (Exception error) { RcLog.e("encoder", "video drain failed", error); main.post(() -> interrupt("视频编码中断")); }
    }

    @SuppressLint("MissingPermission") private void startAudio() {
        try {
            int rate = 48000;
            int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            audioRecord = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min*2, 16384));
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("AudioRecord initialization failed");
            MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1);
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 128000);
            audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            audioCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            if (android.os.Build.VERSION.SDK_INT >= 29) audioRecord.registerAudioRecordingCallback(context.getMainExecutor(), new AudioManager.AudioRecordingCallback() {
                @Override public void onRecordingConfigChanged(java.util.List<AudioRecordingConfiguration> configurations) {
                    for (AudioRecordingConfiguration configuration : configurations) {
                        if (audioRecord != null && configuration.getClientAudioSessionId() == audioRecord.getAudioSessionId()) {
                            boolean muted = configuration.isClientSilenced();
                            if (muted != audioSilenced) { audioSilenced = muted; RcLog.w("audio", "system silenced microphone=" + muted); if (muted) listener.onAudioUnavailable(); }
                            return;
                        }
                    }
                }
            });
            audioCodec.start(); audioRecord.startRecording();
            audioThread = new Thread(this::runAudio, "rc-audio"); audioThread.start();
            RcLog.i("audio", "started 48k mono AAC");
        } catch (Exception error) { RcLog.e("audio", "unavailable; video continues", error); stopAudioResources(); listener.onAudioUnavailable(); }
    }

    private void runAudio() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long lastPts = -1;
        boolean readFailureNotified = false;
        ByteBuffer discardBeforeVideo = ByteBuffer.allocateDirect(4096);
        try {
            while (running) {
                if (videoClockMode == 0) {
                    discardBeforeVideo.clear();
                    audioRecord.read(discardBeforeVideo, discardBeforeVideo.remaining(), AudioRecord.READ_BLOCKING);
                    continue;
                }
                int input = audioCodec.dequeueInputBuffer(100_000);
                if (input >= 0) {
                    ByteBuffer b = audioCodec.getInputBuffer(input);
                    b.clear();
                    int read = audioRecord.read(b, Math.min(b.remaining(), 4096), AudioRecord.READ_BLOCKING);
                    if (read < 0) {
                        if (!readFailureNotified) { RcLog.w("audio", "microphone read=" + read + "; inserting silence"); main.post(listener::onAudioUnavailable); readFailureNotified=true; }
                        b.clear(); b.put(new byte[2048]); read = 2048;
                    } else if (readFailureNotified) { RcLog.i("audio", "microphone read recovered"); readFailureNotified=false; }
                    long durationUs = read * 1_000_000L / (2L * 48000L);
                    long pts = Math.max(lastPts + 1, videoClockNowUs() - durationUs);
                    lastPts = pts;
                    audioCodec.queueInputBuffer(input, 0, read, pts, 0);
                }
                drainAudio(info);
            }
            int input = audioCodec.dequeueInputBuffer(100_000);
            if (input >= 0) audioCodec.queueInputBuffer(input, 0, 0, Math.max(lastPts+1,Math.max(0,videoClockNowUs())), MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            for (int n=0; n<30; n++) { if (drainAudio(info)) break; }
        } catch (Exception error) { RcLog.e("audio", "audio loop failed; video continues", error); main.post(listener::onAudioUnavailable); }
    }

    private boolean drainAudio(MediaCodec.BufferInfo info) throws Exception {
        int index = audioCodec.dequeueOutputBuffer(info, 10_000);
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) samples.format(RollingSamples.AUDIO, audioCodec.getOutputFormat());
        else if (index >= 0) {
            samples.add(RollingSamples.AUDIO, audioCodec.getOutputBuffer(index), info);
            audioCodec.releaseOutputBuffer(index, false);
            return (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
        }
        return false;
    }

    void stop(boolean save) {
        if (!running && samples == null) return;
        RcLog.i("capture", "stop save=" + save + " cachedUs=" + (samples == null ? 0 : samples.cachedDurationUs()));
        running = false;
        if (session != null) { try { session.stopRepeating(); session.abortCaptures(); } catch (Exception error) { RcLog.e("camera", "stopRepeating", error); } session.close(); session = null; }
        if (mirrorInput != null) { mirrorInput.close(); mirrorInput=null; }
        if (videoCodec != null) { try { videoCodec.signalEndOfInputStream(); } catch (Exception error) { RcLog.e("encoder", "video EOS", error); } }
        Thread finalVideo = videoThread, finalAudio = audioThread;
        RollingSamples finalSamples = samples;
        new Thread(() -> {
            try {
                if (finalVideo != null) finalVideo.join(6000);
                if (finalAudio != null) finalAudio.join(6000);
                if (finalVideo != null && finalVideo.isAlive()) RcLog.w("encoder", "video drain still alive at finalize");
                if (finalAudio != null && finalAudio.isAlive()) RcLog.w("audio", "audio drain still alive at finalize");
                releaseCodecs();
                Uri uri = null;
                if (finalSamples != null) {
                    if (save) uri = finalSamples.save(); else finalSamples.discard();
                }
                Uri result = uri;
                main.post(() -> { samples = null; encoderSurface = null; restorePreviewAfterSave(); if (result != null) listener.onSaved(result); else listener.onDiscarded(); });
            } catch (Exception error) {
                RcLog.e("capture", "finalize failed", error);
                if (finalSamples != null) finalSamples.discard();
                main.post(() -> { samples = null; encoderSurface = null; restorePreviewAfterSave(); listener.onError("保存失败：" + error.getMessage()); });
            }
        }, "rc-finalize").start();
    }

    private void releaseCodecs() {
        stopAudioResources();
        if (mirrorInput != null) { mirrorInput.close(); mirrorInput=null; }
        if (videoCodec != null) { try { videoCodec.stop(); } catch (Exception ignored) {} videoCodec.release(); videoCodec = null; }
        if (encoderSurface != null) encoderSurface.release();
    }
    private void restorePreviewAfterSave() {
        if (reopenAfterSave) { reopenAfterSave=false; if (camera!=null && preview.isAvailable()) open(front); }
        else createSession();
    }
    private void stopAudioResources() {
        if (audioRecord != null) { try { audioRecord.stop(); } catch (Exception ignored) {} audioRecord.release(); audioRecord = null; }
        if (audioCodec != null) { try { audioCodec.stop(); } catch (Exception ignored) {} audioCodec.release(); audioCodec = null; }
    }
    private void interrupt(String reason) { if (interrupted) return; interrupted = true; RcLog.w("interrupt", reason); listener.onError(reason); }
    void closeCamera() { openGeneration++; sessionGeneration++; opening=false; main.removeCallbacks(exposureRamp); exposureRampScheduled=false; if (session != null) { session.close(); session = null; } if (camera != null) { camera.close(); camera = null; } if (previewSurface != null) { previewSurface.release(); previewSurface = null; } }
}
