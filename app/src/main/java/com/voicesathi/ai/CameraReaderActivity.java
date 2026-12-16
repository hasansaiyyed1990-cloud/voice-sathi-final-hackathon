package com.voicesathi.ai;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;

import java.io.ByteArrayOutputStream;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;

public final class CameraReaderActivity extends Activity implements TextureView.SurfaceTextureListener {
    public interface OnImageCapturedListener {
        void onImageCaptured(String jpegBase64);
    }

    private static final AtomicReference<OnImageCapturedListener> NEXT = new AtomicReference<>();
    private OnImageCapturedListener registered;

    /** Register before starting this activity. The callback runs once on the main thread. */
    public static void setOnImageCapturedListener(OnImageCapturedListener listener) {
        NEXT.set(listener);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private TextureView preview;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private Surface output;
    private int generation;
    private boolean resumed, pending, ready, capturing, requestedPermission;
    private final Runnable timeout = this::finish;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        registered = NEXT.get();
        setContentView(R.layout.activity_camera_reader);
        preview = findViewById(R.id.reader_preview);
        preview.setSurfaceTextureListener(this);
        findViewById(R.id.reader_root).setOnClickListener(v -> capture());
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startPreview();
        } else if (!requestedPermission) {
            requestedPermission = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != 1) return;
        if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) finish();
        else startPreview();
    }

    @SuppressLint("MissingPermission")
    private void startPreview() {
        if (!resumed || isFinishing() || capturing || output != null || !preview.isAvailable()
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            return;
        int token = ++generation;
        main.postDelayed(timeout, 10000);
        try {
            CameraManager manager = getSystemService(CameraManager.class);
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics info = manager.getCameraCharacteristics(id);
                if (!Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK)
                        .equals(info.get(CameraCharacteristics.LENS_FACING))) continue;
                StreamConfigurationMap map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map == null) continue;
                Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
                if (sizes == null || sizes.length == 0) continue;
                Size size = sizes[0];
                for (Size candidate : sizes) {
                    if (Math.abs(candidate.getWidth() - 1280) < Math.abs(size.getWidth() - 1280))
                        size = candidate;
                }
                SurfaceTexture texture = preview.getSurfaceTexture();
                texture.setDefaultBufferSize(size.getWidth(), size.getHeight());
                output = new Surface(texture);
                int rotation = getWindowManager().getDefaultDisplay().getRotation() * 90;
                boolean swap = info.get(CameraCharacteristics.SENSOR_ORIENTATION) % 180 != 0;
                int w = swap ? size.getHeight() : size.getWidth();
                int h = swap ? size.getWidth() : size.getHeight();
                View root = findViewById(R.id.reader_root);
                boolean sideways = rotation % 180 != 0;
                float scale = Math.max(root.getWidth() / (float) (sideways ? h : w),
                        root.getHeight() / (float) (sideways ? w : h));
                preview.setRotation(-rotation);
                preview.setScaleX(scale * w / preview.getWidth());
                preview.setScaleY(scale * h / preview.getHeight());
                manager.openCamera(id, new CameraDevice.StateCallback() {
                    @Override public void onOpened(CameraDevice device) {
                        if (token != generation || isFinishing()) {
                            device.close();
                            return;
                        }
                        camera = device;
                        configure(token);
                    }
                    @Override public void onDisconnected(CameraDevice device) {
                        device.close();
                        if (token == generation) finish();
                    }
                    @Override public void onError(CameraDevice device, int error) {
                        onDisconnected(device);
                    }
                }, main);
                return;
            }
        } catch (CameraAccessException | RuntimeException unavailable) {
            // No usable camera.
        }
        finish();
    }

    private void configure(int token) {
        try {
            CaptureRequest.Builder request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(output);
            camera.createCaptureSession(Collections.singletonList(output),
                    new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession active) {
                    if (token != generation || isFinishing()) {
                        active.close();
                        return;
                    }
                    session = active;
                    try {
                        active.setRepeatingRequest(request.build(), null, main);
                        main.postDelayed(() -> {
                            if (generation == token) capture();
                        }, 1500);
                    } catch (CameraAccessException | RuntimeException e) {
                        finish();
                    }
                }
                @Override public void onConfigureFailed(CameraCaptureSession failed) {
                    if (generation == token) finish();
                }
            }, main);
        } catch (CameraAccessException | RuntimeException e) {
            finish();
        }
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {
        if (session == null || ready) return;
        ready = true;
        if (pending) capture();
    }

    private void capture() {
        if (capturing || !resumed || isFinishing()) return;
        if (!ready) {
            pending = true;
            return;
        }
        capturing = true;
        try {
            // Read only the camera layer, excluding the hint. Apply the display rotation
            // separately because TextureView.getBitmap ignores View-level transforms.
            int angle = (int) preview.getRotation();
            boolean turn = angle % 180 != 0;
            float w = preview.getWidth() * preview.getScaleX();
            float h = preview.getHeight() * preview.getScaleY();
            float scale = Math.min(1f, 512f / (turn ? h : w));
            Bitmap frame = preview.getBitmap(Math.round(w * scale), Math.round(h * scale));
            if (frame == null) {
                finish();
                return;
            }
            closeCamera();
            new Thread(() -> encode(frame, angle), "ReaderJPEG").start();
        } catch (RuntimeException e) {
            finish();
        }
    }

    private void encode(Bitmap frame, int angle) {
        Bitmap upright = frame;
        String encoded = null;
        try {
            android.graphics.Matrix matrix = new android.graphics.Matrix();
            matrix.setRotate(angle);
            upright = Bitmap.createBitmap(frame, 0, 0, frame.getWidth(), frame.getHeight(), matrix, true);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (upright.compress(Bitmap.CompressFormat.JPEG, 90, bytes))
                encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
        } finally {
            if (upright != frame) upright.recycle();
            frame.recycle();
            String result = encoded;
            main.post(() -> {
                if (isDestroyed() || isFinishing()) return;
                boolean deliver = NEXT.compareAndSet(registered, null);
                finish();
                if (deliver && registered != null && result != null) registered.onImageCaptured(result);
            });
        }
    }

    private void closeCamera() {
        generation++;
        main.removeCallbacks(timeout);
        ready = false;
        if (session != null) session.close();
        session = null;
        if (camera != null) camera.close();
        camera = null;
        if (output != null) output.release();
        output = null;
    }

    @Override protected void onPause() {
        resumed = false;
        closeCamera();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (isFinishing()) NEXT.compareAndSet(registered, null);
        super.onDestroy();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {
        startPreview();
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        closeCamera();
        return true;
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int w, int h) {}
}
