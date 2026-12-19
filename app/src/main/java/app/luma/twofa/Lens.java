package app.luma.twofa;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.*;
import android.util.Size;
import android.view.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single owner of Camera2 resources. Image decoding never runs on the camera or UI thread. */
final class Lens implements TextureView.SurfaceTextureListener {
    interface Events {
        void ready(boolean flash, float maxZoom);

        void firstFrame();

        void found(String text);

        void error(String description);
    }

    private final Context app;
    private final FrameDecoder decoder = new FrameDecoder();
    private final ScanGate gate;
    private final boolean economical;
    private final TextureView preview;
    private final Events events;
    private final HandlerThread thread = new HandlerThread("Camera");
    private final Handler camera;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService readers = Executors.newSingleThreadExecutor();
    private final AtomicBoolean decoding = new AtomicBoolean();
    private volatile boolean closed, delivered;
    private CameraDevice device;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    private ImageReader sink;
    private Surface surface;
    private volatile Size output;
    private volatile int sensor;
    private int focus = CaptureRequest.CONTROL_AF_MODE_OFF;
    private boolean flash, torch;
    private float capacity = 1, zoom = 1;
    private Rect active;
    private boolean opening, released;
    private int phase, samples;
    private long next;
    private volatile long lastCost;
    private volatile boolean desiredTorch;
    private volatile float desiredZoom = 1f;
    private final Runnable applyOptions = () -> {
        if (closed) return;
        float z = Math.min(capacity, Math.max(1, desiredZoom));
        if (torch == desiredTorch && zoom == z) return;
        torch = desiredTorch;
        zoom = z;
        update();
    };

    Lens(Context context, TextureView view, ScanGate gate, boolean economical, Events listener) {
        app = context.getApplicationContext();
        this.gate = gate;
        this.economical = economical;
        gate.restart();
        preview = view;
        events = listener;
        thread.start();
        camera = new Handler(thread.getLooper());
        preview.setSurfaceTextureListener(this);
        if (preview.isAvailable())
            onSurfaceTextureAvailable(
                    preview.getSurfaceTexture(), preview.getWidth(), preview.getHeight());
    }

    public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        camera.post(() -> open(texture));
    }

    public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
        transform();
    }

    public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        if (!closed) fail("Камера приостановлена");
        return true;
    }

    private boolean visible;

    public void onSurfaceTextureUpdated(SurfaceTexture texture) {
        if (!closed && !visible) {
            visible = true;
            events.firstFrame();
        }
    }

    private void fail(String msg) {
        ui.post(
                () -> {
                    if (!closed && !delivered) events.error(msg);
                });
    }

    private static Size closest(Size[] options, List<Size> common) {
        Size chosen = null;
        long best = Long.MAX_VALUE;
        for (Size s : options) {
            if (common != null && !common.contains(s)) continue;
            int w = s.getWidth(), h = s.getHeight();
            long cost = (w > 1920 || h > 1080 ? 1000000 : 0)
                    + Math.abs(1280 - w) + Math.abs(720 - h);
            if (cost < best) {
                best = cost;
                chosen = s;
            }
        }
        return chosen;
    }

    @SuppressLint("MissingPermission")
    private void open(SurfaceTexture texture) {
        if (closed || opening || device != null || sink != null) return;
        try {
            CameraManager manager = app.getSystemService(CameraManager.class);
            String id = null;
            CameraCharacteristics c = null;
            for (String name : manager.getCameraIdList()) {
                CameraCharacteristics info = manager.getCameraCharacteristics(name);
                boolean back = Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK)
                        .equals(info.get(CameraCharacteristics.LENS_FACING));
                if (id == null || back) {
                    id = name;
                    c = info;
                }
                if (back) break;
            }
            if (id == null) {
                fail("Камера не найдена");
                return;
            }
            if (closed) return;
            StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) throw new IllegalStateException();
            Size[] yuv = map.getOutputSizes(ImageFormat.YUV_420_888);
            Size[] previews = map.getOutputSizes(SurfaceTexture.class);
            Size chosen = closest(previews, Arrays.asList(yuv));
            // Some devices expose disjoint preview and analysis stream sizes.
            Size analysis = chosen;
            if (chosen == null) {
                chosen = closest(previews, null);
                analysis = closest(yuv, null);
            }
            if (chosen == null || analysis == null) throw new IllegalStateException();
            Integer angle = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensor = angle == null ? 90 : angle;
            output = chosen;
            flash = Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
            active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Float max = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            if (active != null && max != null) capacity = Math.max(1, Math.min(3, max));
            int[] modes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            if (modes != null)
                for (int mode : modes) {
                    if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) focus = mode;
                    if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) {
                        focus = mode;
                        break;
                    }
                }
            int w = chosen.getWidth(), h = chosen.getHeight();
            texture.setDefaultBufferSize(w, h);
            surface = new Surface(texture);
            sink = ImageReader.newInstance(analysis.getWidth(), analysis.getHeight(),
                    ImageFormat.YUV_420_888, 2);
            sink.setOnImageAvailableListener(this::onFrame, camera);
            ui.post(this::transform);
            if (closed) return;
            opening = true;
            manager.openCamera(
                        id,
                        new CameraDevice.StateCallback() {
                            public void onOpened(CameraDevice d) {
                                opening = false;
                                if (closed) {
                                    d.close();
                                    if (released) thread.quitSafely();
                                    return;
                                }
                                device = d;
                                configure();
                            }

                            public void onDisconnected(CameraDevice d) {
                                opening = false;
                                d.close();
                                if (released) thread.quitSafely();
                                else fail("Камера отключена");
                            }

                            public void onError(CameraDevice d, int code) {
                                opening = false;
                                d.close();
                                if (released) thread.quitSafely();
                                else fail("Камера занята или отключена");
                            }
                        },
                        camera);
        } catch (Exception | OutOfMemoryError e) {
            opening = false;
            fail("Не удалось запустить камеру");
        }
    }

    private void transform() {
        if (closed || output == null || preview.getDisplay() == null) return;
        float w = preview.getWidth(), h = preview.getHeight(), x = w / 2, y = h / 2;
        if (w == 0 || h == 0) return;
        int rotation = preview.getDisplay().getRotation();
        boolean sideways = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270;
        boolean swap = (sensor % 180 != 0) != sideways;
        float targetW = swap ? output.getHeight() : output.getWidth();
        float targetH = swap ? output.getWidth() : output.getHeight();
        float scale = Math.max(w / targetW, h / targetH);
        Matrix matrix = new Matrix();
        if (sideways) {
            matrix.setScale(targetH * scale / w, targetW * scale / h, x, y);
            matrix.postRotate(rotation == Surface.ROTATION_90 ? -90 : 90, x, y);
        } else {
            matrix.setScale(targetW * scale / w, targetH * scale / h, x, y);
            if (rotation == Surface.ROTATION_180) matrix.postRotate(180, x, y);
        }
        preview.setTransform(matrix);
    }

    private void configure() {
        try {
            request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(surface);
            request.addTarget(sink.getSurface());
            request.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
            request.set(CaptureRequest.CONTROL_AF_MODE, focus);
            request.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            device.createCaptureSession(
                    Arrays.asList(surface, sink.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        public void onConfigured(CameraCaptureSession s) {
                            if (closed) {
                                s.close();
                                return;
                            }
                            session = s;
                            update();
                            ui.post(
                                    () -> {
                                        if (!closed && !delivered) events.ready(flash, capacity);
                                    });
                        }

                        public void onConfigureFailed(CameraCaptureSession s) {
                            s.close();
                            fail("Камера не поддерживает этот режим");
                        }
                    },
                    camera);
        } catch (Exception e) {
            fail("Не удалось настроить камеру");
        }
    }

    void options(boolean light, float factor) {
        if (closed || delivered) return;
        desiredTorch = light;
        desiredZoom = factor;
        camera.removeCallbacks(applyOptions);
        camera.post(applyOptions);
    }

    private void update() {
        if (closed || session == null) return;
        try {
            if (flash)
                request.set(
                        CaptureRequest.FLASH_MODE,
                        torch ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            if (active != null && capacity > 1) {
                Rect crop = new Rect(active);
                crop.inset(
                        (int) (active.width() * (1 - 1 / zoom) / 2),
                        (int) (active.height() * (1 - 1 / zoom) / 2));
                request.set(CaptureRequest.SCALER_CROP_REGION, crop);
            }
            session.setRepeatingRequest(request.build(), null, camera);
        } catch (Exception e) {
            fail("Не удалось обновить настройки камеры");
        }
    }

    private void onFrame(ImageReader reader) {
        if (closed || delivered) return;
        boolean acquired = false;
        try (Image frame = reader.acquireLatestImage()) {
            long now = SystemClock.elapsedRealtime();
            if (frame == null || now < next || !decoding.compareAndSet(false, true)) return;
            acquired = true;
            // Faster first pass, then reduce polling. Never queue another frame.
            int interval = samples < 6 ? 85 : economical ? 180 : 120;
            next = now + Math.max(interval, Math.min(350L, lastCost * 2));
            Image.Plane y = frame.getPlanes()[0];
            int current = phase;
            decoder.capture(y.getBuffer(), frame.getWidth(), frame.getHeight(),
                    y.getRowStride(), y.getPixelStride(), current);
            phase = (current + 1) % 6;
            if (samples < 6) samples++;
            readers.execute(() -> decode(current));
            acquired = false; // worker releases the reservation
        } catch (RuntimeException | OutOfMemoryError problem) {
            if (acquired) {
                decoding.set(false);
                fail("Не удалось обработать кадр");
            }
        }
    }

    private void decode(int current) {
        long start = SystemClock.elapsedRealtime();
        try {
            if (closed) return;
            String value = decoder.read();
            if (!closed && gate.candidate(value, current, SystemClock.elapsedRealtime())) {
                delivered = true;
                ui.post(() -> {
                    if (!closed) {
                        gate.delivered(value);
                        events.found(value);
                    }
                });
            }
        } catch (RuntimeException | OutOfMemoryError error) {
            fail("Не удалось распознать кадр");
        } finally {
            lastCost = SystemClock.elapsedRealtime() - start;
            decoding.set(false);
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        preview.setSurfaceTextureListener(null);
        ui.removeCallbacksAndMessages(null);
        camera.post(() -> {
            readers.shutdownNow();
            // The camera callback queue must stay alive if close races openCamera().
            // Otherwise a late onOpened cannot close the device.
            try {
                if (sink != null) sink.setOnImageAvailableListener(null, null);
            } catch (RuntimeException ignored) {}
            try {
                if (session != null) session.close();
            } catch (RuntimeException ignored) {}
            try {
                if (device != null) device.close();
            } catch (RuntimeException ignored) {}
            try {
                if (sink != null) sink.close();
            } catch (RuntimeException ignored) {}
            if (surface != null) surface.release();
            released = true;
            if (!opening) thread.quitSafely();
        });
    }
}
