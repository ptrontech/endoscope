package com.ptron.endoscope;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.media.MediaActionSound;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.herohan.uvcapp.CameraException;
import com.herohan.uvcapp.CameraHelper;
import com.herohan.uvcapp.ICameraHelper;
import com.herohan.uvcapp.ImageCapture;
import com.herohan.uvcapp.ImageCaptureConfig;
import com.herohan.uvcapp.VideoCapture;
import com.herohan.uvcapp.VideoCaptureConfig;
import com.serenegiant.usb.Size;
import com.serenegiant.usb.UVCCamera;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PERMS = 41;
    private static final int COLOR_WAIT = 0xFF8A93A0;
    private static final int COLOR_BUSY = 0xFFFFB020;
    private static final int COLOR_LIVE = 0xFF3DDC84;
    private static final int COLOR_ERR = 0xFFFF3B4E;

    // Caméra
    private ICameraHelper cam;
    private UsbDevice currentDevice;
    private boolean cameraOpen = false;
    private SurfaceTexture surfaceTex;
    private boolean surfaceAttached = false;
    private int vw = 640, vh = 480;
    private long lastFrameAt = 0;
    private long sizeAppliedAt = 0;

    // Affichage
    private int rotation = 0;
    private boolean mirror = false;
    private float zoom = 1f;

    // Vues
    private FrameLayout stage;
    private TextureView preview;
    private View flash, emptyState, statusDot, bottomBar;
    private TextView statusText, btnQuality, recBadge, zoomBadge, rotLabel, emptySub;
    private ImageButton btnShutter, btnRecord, btnRotate, btnMirror, btnUsb;
    private ImageView thumb;
    private View sheet;
    private ScrollView sheetScroll;
    private LinearLayout ctlList;
    private ImageControls imgCtl;
    private long lastShotAt = 0;

    // « Photo nette » : rafale de 8 images fusionnées
    private static final int BURST = 8;
    private boolean stackMode;
    private List<int[]> burst;
    private int burstRot;
    private boolean burstMir;
    private float burstZoom;
    private ImageButton btnStack;
    private TextView busyBadge;

    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private MediaActionSound sound;

    private Uri lastUri;
    private boolean lastIsVideo;
    private boolean recording = false;
    private long recStart;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = getSharedPreferences("endoscope", MODE_PRIVATE);
        rotation = prefs.getInt("rot", 0);
        mirror = prefs.getBoolean("mirror", false);

        stage = findViewById(R.id.stage);
        preview = findViewById(R.id.preview);
        flash = findViewById(R.id.flash);
        emptyState = findViewById(R.id.emptyState);
        emptySub = findViewById(R.id.emptySub);
        statusDot = findViewById(R.id.statusDot);
        statusText = findViewById(R.id.statusText);
        btnQuality = findViewById(R.id.btnQuality);
        recBadge = findViewById(R.id.recBadge);
        zoomBadge = findViewById(R.id.zoomBadge);
        rotLabel = findViewById(R.id.rotLabel);
        bottomBar = findViewById(R.id.bottomBar);
        btnShutter = findViewById(R.id.btnShutter);
        btnRecord = findViewById(R.id.btnRecord);
        btnRotate = findViewById(R.id.btnRotate);
        btnMirror = findViewById(R.id.btnMirror);
        btnUsb = findViewById(R.id.btnUsb);
        thumb = findViewById(R.id.thumb);
        sheet = findViewById(R.id.sheet);
        sheetScroll = findViewById(R.id.sheetScroll);
        ctlList = findViewById(R.id.ctlList);
        imgCtl = new ImageControls(prefs);
        btnStack = findViewById(R.id.btnStack);
        busyBadge = findViewById(R.id.busyBadge);
        stackMode = prefs.getBoolean("stack", true);
        btnStack.setOnClickListener(v -> {
            stackMode = !stackMode;
            prefs.edit().putBoolean("stack", stackMode).apply();
            updateToolState();
            toast(stackMode ? "Photo nette : 8 images fusionnées, tiens 1 s sans bouger"
                    : "Photo nette désactivée (photo instantanée)");
        });

        try {
            sound = new MediaActionSound();
            sound.load(MediaActionSound.SHUTTER_CLICK);
            sound.load(MediaActionSound.START_VIDEO_RECORDING);
            sound.load(MediaActionSound.STOP_VIDEO_RECORDING);
        } catch (Throwable ignored) {
            sound = null;
        }

        preview.setSurfaceTextureListener(textureListener);
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) layoutPreview();
        });
        setupGestures();

        btnShutter.setOnClickListener(v -> takePhoto());
        btnRecord.setOnClickListener(v -> toggleRecord());
        btnRotate.setOnClickListener(v -> {
            rotation = (rotation + 90) % 360;
            prefs.edit().putInt("rot", rotation).apply();
            updateToolState();
            layoutPreview();
        });
        btnMirror.setOnClickListener(v -> {
            mirror = !mirror;
            prefs.edit().putBoolean("mirror", mirror).apply();
            updateToolState();
            applyTransform();
        });
        btnQuality.setOnClickListener(v -> showQualityDialog());
        btnUsb.setOnClickListener(v -> showUsbDiagnostic());
        findViewById(R.id.btnDiag).setOnClickListener(v -> showUsbDiagnostic());
        findViewById(R.id.btnGallery).setOnClickListener(v -> openLast());
        findViewById(R.id.btnTune).setOnClickListener(v -> toggleSheet());
        findViewById(R.id.btnCloseSheet).setOnClickListener(v -> hideSheet());
        findViewById(R.id.btnReset).setOnClickListener(v -> {
            if (cam == null || !cameraOpen) return;
            imgCtl.resetAll(cam.getUVCControl(), () -> {
                toast("Réglages d'origine rétablis");
                buildSheet();
            });
        });

        updateToolState();
        showWaiting(getString(R.string.status_wait), COLOR_WAIT);
        restoreLastThumb();
    }

    // ------------------------------------------------------------------ cycle de vie

    @Override
    protected void onStart() {
        super.onStart();
        if (hasPermissions()) {
            initCamera();
        } else {
            requestPermissions(neededPermissions(), REQ_PERMS);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (cam != null && recording) {
            try { cam.stopRecording(); } catch (Throwable ignored) { }
        }
        releaseCamera();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdown();
        imgCtl.shutdown();
        if (sound != null) sound.release();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        ui.post(this::layoutPreview);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    // ------------------------------------------------------------------ permissions

    private String[] neededPermissions() {
        if (Build.VERSION.SDK_INT < 29) {
            return new String[]{Manifest.permission.CAMERA, Manifest.permission.WRITE_EXTERNAL_STORAGE};
        }
        return new String[]{Manifest.permission.CAMERA};
    }

    private boolean hasPermissions() {
        for (String p : neededPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMS) return;
        if (hasPermissions()) {
            initCamera();
        } else {
            showWaiting("Accès caméra refusé", COLOR_ERR);
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Autorisation nécessaire")
                    .setMessage(R.string.cam_permission)
                    .setPositiveButton("Ouvrir les réglages", (d, w) -> {
                        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", getPackageName(), null));
                        startActivity(i);
                    })
                    .setNegativeButton("Plus tard", null)
                    .show();
        }
    }

    // ------------------------------------------------------------------ caméra UVC

    private void initCamera() {
        if (cam != null) return;
        cam = new CameraHelper();
        VideoCaptureConfig vcfg = cam.getVideoCaptureConfig();
        if (vcfg != null) {
            vcfg.setAudioCaptureEnable(false); // l'endoscope n'a pas de micro
            vcfg.setBitRate(16 * 1000 * 1000); // vidéo plus nette (16 Mbit/s)
            cam.setVideoCaptureConfig(vcfg);
        }
        ImageCaptureConfig icfg = cam.getImageCaptureConfig();
        if (icfg != null) {
            icfg.setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY);
            icfg.setJpegCompressionQuality(100);
            cam.setImageCaptureConfig(icfg);
        }
        cam.setStateCallback(stateCallback);
    }

    private void releaseCamera() {
        if (cam != null) {
            try {
                if (surfaceTex != null && surfaceAttached) cam.removeSurface(surfaceTex);
            } catch (Throwable ignored) { }
            try { cam.release(); } catch (Throwable ignored) { }
            cam = null;
        }
        surfaceAttached = false;
        cameraOpen = false;
        currentDevice = null;
        setRecordingUi(false);
        showWaiting(getString(R.string.status_wait), COLOR_WAIT);
    }

    private final ICameraHelper.StateCallback stateCallback = new ICameraHelper.StateCallback() {
        @Override
        public void onAttach(UsbDevice device) {
            if (cam == null) return;
            if (currentDevice != null && !currentDevice.equals(device)) return;
            showWaiting(getString(R.string.status_connecting), COLOR_BUSY);
            cam.selectDevice(device);
        }

        @Override
        public void onDeviceOpen(UsbDevice device, boolean isFirstOpen) {
            if (cam == null) return;
            currentDevice = device;
            cam.openCamera();
        }

        @Override
        public void onCameraOpen(UsbDevice device) {
            if (cam == null) return;
            cameraOpen = true;

            Size cur = cam.getPreviewSize();
            if (cur != null) { vw = cur.width; vh = cur.height; }

            Size want = chooseSize(cam.getSupportedSizeList(), cur);
            if (want != null && (cur == null || want.width != cur.width
                    || want.height != cur.height || want.type != cur.type)) {
                cam.setPreviewSize(want);
                vw = want.width;
                vh = want.height;
                watchFirstFrame(cur);
            }
            cam.startPreview();

            showLive();
            attachSurface();
            layoutPreview();

            // bouton photo du câble (si la caméra en a un)
            cam.setButtonCallback((button, state) -> {
                if (state != 0) ui.post(() -> takePhoto());
            });
            // réglages image mémorisés
            ui.postDelayed(() -> {
                if (cam != null && cameraOpen) imgCtl.applySaved(cam.getUVCControl());
            }, 700);
        }

        @Override
        public void onCameraClose(UsbDevice device) {
            cameraOpen = false;
            cancelBurst();
            hideSheet();
            if (cam != null && surfaceTex != null && surfaceAttached) {
                try { cam.removeSurface(surfaceTex); } catch (Throwable ignored) { }
            }
            surfaceAttached = false;
            setRecordingUi(false);
        }

        @Override
        public void onDeviceClose(UsbDevice device) {
        }

        @Override
        public void onDetach(UsbDevice device) {
            if (currentDevice == null || currentDevice.equals(device)) {
                currentDevice = null;
                cameraOpen = false;
                surfaceAttached = false;
                setRecordingUi(false);
                showWaiting(getString(R.string.status_wait), COLOR_WAIT);
            }
        }

        @Override
        public void onCancel(UsbDevice device) {
            showWaiting("Accès USB refusé — rebranche la caméra", COLOR_ERR);
        }

        @Override
        public void onError(UsbDevice device, CameraException e) {
            showWaiting("Erreur caméra — débranche / rebranche", COLOR_ERR);
        }
    };

    /** Résolution : celle choisie par l'utilisateur, sinon la meilleure MJPEG jusqu'à 1080p. */
    private Size chooseSize(List<Size> list, Size cur) {
        if (list == null || list.isEmpty()) return null;
        int pw = prefs.getInt("w", 0), ph = prefs.getInt("h", 0);
        Size best = null;
        if (pw > 0) {
            for (Size s : list) {
                if (s.width == pw && s.height == ph) {
                    if (best == null || s.type == UVCCamera.UVC_VS_FRAME_MJPEG) best = s;
                }
            }
            if (best != null) return best;
        }
        for (Size s : list) {
            if (s.type != UVCCamera.UVC_VS_FRAME_MJPEG || s.width > 1920) continue;
            if (best == null || s.width * s.height > best.width * best.height) best = s;
        }
        return best != null ? best : cur;
    }

    /** Si la nouvelle résolution ne donne aucune image, on revient à la résolution d'origine au prochain branchement. */
    private void watchFirstFrame(final Size fallback) {
        sizeAppliedAt = System.currentTimeMillis();
        ui.postDelayed(() -> {
            if (!cameraOpen || !surfaceAttached) return;
            if (lastFrameAt < sizeAppliedAt) {
                if (fallback != null) {
                    prefs.edit().putInt("w", fallback.width).putInt("h", fallback.height).apply();
                }
                showWaiting("Résolution non supportée — rebranche la caméra", COLOR_ERR);
            }
        }, 6000);
    }

    private void applySize(Size s) {
        if (cam == null || !cameraOpen || s == null) return;
        if (recording) {
            toast("Arrête la vidéo avant de changer la qualité");
            return;
        }
        final Size before = cam.getPreviewSize();
        cam.stopPreview();
        cam.setPreviewSize(s);
        cam.startPreview();
        vw = s.width;
        vh = s.height;
        prefs.edit().putInt("w", vw).putInt("h", vh).apply();
        if (surfaceTex != null) surfaceTex.setDefaultBufferSize(vw, vh);
        watchFirstFrame(before);
        showLive();
        layoutPreview();
    }

    // ------------------------------------------------------------------ surface d'affichage

    private final TextureView.SurfaceTextureListener textureListener = new TextureView.SurfaceTextureListener() {
        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
            surfaceTex = st;
            surfaceAttached = false;
            attachSurface();
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
            st.setDefaultBufferSize(vw, vh);
        }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
            if (cam != null && surfaceAttached) {
                try { cam.removeSurface(st); } catch (Throwable ignored) { }
            }
            surfaceAttached = false;
            surfaceTex = null;
            ui.postDelayed(() -> { try { st.release(); } catch (Throwable ignored) { } }, 500);
            return false;
        }

        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture st) {
            lastFrameAt = System.currentTimeMillis();
            if (burst != null && burst.size() < BURST) grabBurstFrame();
        }
    };

    private void attachSurface() {
        if (cam != null && cameraOpen && surfaceTex != null && !surfaceAttached) {
            surfaceTex.setDefaultBufferSize(vw, vh);
            cam.addSurface(surfaceTex, false);
            surfaceAttached = true;
        }
    }

    /** Ajuste la vue pour garder le bon format d'image, avec la rotation choisie. */
    private void layoutPreview() {
        int cw = stage.getWidth(), ch = stage.getHeight();
        if (cw == 0 || ch == 0) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) preview.getLayoutParams();
        if (!cameraOpen) {
            lp.width = 1;
            lp.height = 1;
        } else {
            boolean swap = rotation % 180 != 0;
            float dispW = swap ? vh : vw;
            float dispH = swap ? vw : vh;
            float s = Math.min(cw / dispW, ch / dispH);
            int boxW = Math.round(dispW * s);
            int boxH = Math.round(dispH * s);
            lp.width = swap ? boxH : boxW;
            lp.height = swap ? boxW : boxH;
        }
        lp.gravity = Gravity.CENTER;
        preview.setLayoutParams(lp);
        applyTransform();
    }

    private void applyTransform() {
        boolean swap = rotation % 180 != 0;
        float m = mirror ? -1f : 1f;
        preview.setRotation(rotation);
        // miroir gauche/droite tel qu'on le voit à l'écran, quelle que soit la rotation
        preview.setScaleX(zoom * (swap ? 1f : m));
        preview.setScaleY(zoom * (swap ? m : 1f));
    }

    // ------------------------------------------------------------------ gestes (zoom)

    private void setupGestures() {
        final ScaleGestureDetector scale = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector d) {
                        zoom = Math.max(1f, Math.min(6f, zoom * d.getScaleFactor()));
                        applyTransform();
                        showZoomBadge();
                        return true;
                    }
                });
        final GestureDetector taps = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (sheet.getVisibility() == View.VISIBLE) hideSheet();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                zoom = (zoom > 1.05f) ? 1f : 2f;
                applyTransform();
                showZoomBadge();
                return true;
            }
        });
        stage.setOnTouchListener((v, e) -> {
            scale.onTouchEvent(e);
            taps.onTouchEvent(e);
            return true;
        });
    }

    private final Runnable hideZoom = () -> zoomBadge.animate().alpha(0f).setDuration(250)
            .withEndAction(() -> zoomBadge.setVisibility(View.GONE)).start();

    private void showZoomBadge() {
        zoomBadge.setText(String.format(Locale.US, "%.1f×", zoom));
        zoomBadge.animate().cancel();
        zoomBadge.setAlpha(1f);
        zoomBadge.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideZoom);
        ui.postDelayed(hideZoom, 900);
    }

    // ------------------------------------------------------------------ photo

    private void takePhoto() {
        if (cam == null || !cameraOpen) {
            toast(getString(R.string.no_camera));
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastShotAt < 700 || burst != null) return;
        lastShotAt = now;
        if (stackMode) {
            startBurst();
            return;
        }
        flashScreen();
        if (sound != null) sound.play(MediaActionSound.SHUTTER_CLICK);
        final int rot = rotation;
        final boolean mir = mirror;
        final float z = zoom;
        final ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageCapture.OutputFileOptions options = new ImageCapture.OutputFileOptions.Builder(bos).build();
        try {
            cam.takePicture(options, new ImageCapture.OnImageCaptureCallback() {
                @Override
                public void onImageSaved(ImageCapture.OutputFileResults outputFileResults) {
                    final byte[] data = bos.toByteArray();
                    io.execute(() -> {
                        if (rot == 0 && !mir && z < 1.01f && data.length > 0) {
                            saveRawJpeg(data); // qualité d'origine, sans recompression
                            return;
                        }
                        Bitmap src = BitmapFactory.decodeByteArray(data, 0, data.length);
                        if (src == null) {
                            ui.post(() -> photoFromPreview(rot, mir, z));
                        } else {
                            finishPhoto(src, rot, mir, z);
                        }
                    });
                }

                @Override
                public void onError(int imageCaptureError, String message, Throwable cause) {
                    ui.post(() -> photoFromPreview(rot, mir, z));
                }
            });
        } catch (Throwable t) {
            photoFromPreview(rot, mir, z);
        }
    }

    /** Solution de secours : capture directe de l'image affichée. */
    private void photoFromPreview(final int rot, final boolean mir, final float z) {
        if (!preview.isAvailable()) {
            toast("Photo impossible, réessaie");
            return;
        }
        final Bitmap src = preview.getBitmap(vw, vh);
        if (src == null) {
            toast("Photo impossible, réessaie");
            return;
        }
        io.execute(() -> finishPhoto(src, rot, mir, z));
    }

    /** Applique zoom, rotation et miroir (comme à l'écran) puis enregistre dans la galerie. */
    private void finishPhoto(Bitmap src, int rot, boolean mir, float z) {
        finishPhoto(src, rot, mir, z, getString(R.string.photo_saved));
    }

    private void finishPhoto(Bitmap src, int rot, boolean mir, float z, final String okMessage) {
        try {
            int w = src.getWidth(), h = src.getHeight();
            int cw = Math.max(1, Math.round(w / z));
            int ch = Math.max(1, Math.round(h / z));
            int x = (w - cw) / 2, y = (h - ch) / 2;
            Matrix m = new Matrix();
            m.postRotate(rot);
            if (mir) m.postScale(-1f, 1f);
            Bitmap out = Bitmap.createBitmap(src, x, y, cw, ch, m, true);
            final Uri uri = saveJpeg(out);
            final Bitmap small = ThumbnailUtils.extractThumbnail(out, 160, 160);
            ui.post(() -> {
                if (uri != null) {
                    lastUri = uri;
                    lastIsVideo = false;
                    prefs.edit().putString("last", uri.toString()).putBoolean("lastVideo", false).apply();
                    setThumb(small);
                    toast(okMessage);
                } else {
                    toast("Échec de l'enregistrement de la photo");
                }
            });
        } catch (Throwable t) {
            ui.post(() -> toast("Erreur photo : " + t.getMessage()));
        }
    }

    private void saveRawJpeg(byte[] data) {
        try {
            final Uri uri = insertImage();
            if (uri == null) throw new Exception("insert");
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new Exception("stream");
                os.write(data);
            }
            finishPending(uri);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 8;
            Bitmap small = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            ui.post(() -> {
                lastUri = uri;
                lastIsVideo = false;
                prefs.edit().putString("last", uri.toString()).putBoolean("lastVideo", false).apply();
                if (small != null) setThumb(small);
                toast(getString(R.string.photo_saved));
            });
        } catch (Throwable t) {
            ui.post(() -> toast("Échec de l'enregistrement de la photo"));
        }
    }

    private Uri insertImage() {
        String name = fileName(".jpg");
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        if (Build.VERSION.SDK_INT >= 29) {
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/Endoscope");
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "Endoscope");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            cv.put(MediaStore.MediaColumns.DATA, new File(dir, name).getAbsolutePath());
        }
        return getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
    }

    private void finishPending(Uri uri) {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            getContentResolver().update(uri, done, null, null);
        }
    }

    private String fileName(String ext) {
        return "ENDO_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ext;
    }

    private Uri saveJpeg(Bitmap bmp) throws Exception {
        Uri uri = insertImage();
        if (uri == null) return null;
        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
            if (os == null) return null;
            bmp.compress(Bitmap.CompressFormat.JPEG, 97, os);
        }
        finishPending(uri);
        return uri;
    }

    private final Runnable burstTimeout = this::finishBurst;

    private void startBurst() {
        burst = new ArrayList<>();
        burstRot = rotation;
        burstMir = mirror;
        burstZoom = zoom;
        if (sound != null) sound.play(MediaActionSound.SHUTTER_CLICK);
        showBusy("Ne bouge pas…");
        ui.postDelayed(burstTimeout, 2500);
    }

    private void grabBurstFrame() {
        try {
            if (!preview.isAvailable()) return;
            Bitmap b = preview.getBitmap(vw, vh);
            if (b == null) return;
            int[] px = new int[vw * vh];
            b.getPixels(px, 0, vw, 0, 0, vw, vh);
            b.recycle();
            burst.add(px);
            if (burst.size() >= BURST) finishBurst();
        } catch (Throwable t) {
            finishBurst();
        }
    }

    private void finishBurst() {
        ui.removeCallbacks(burstTimeout);
        final List<int[]> frames = burst;
        burst = null;
        if (frames == null) return;
        flashScreen();
        final int rot = burstRot, w = vw, h = vh;
        final boolean mir = burstMir;
        final float z = burstZoom;
        if (frames.size() < 2) {
            hideBusy();
            photoFromPreview(rot, mir, z);
            return;
        }
        showBusy("Traitement…");
        io.execute(() -> {
            try {
                Stacker.Result r = Stacker.stack(frames, w, h, 2);
                Bitmap bmp = Bitmap.createBitmap(r.argb, r.width, r.height, Bitmap.Config.ARGB_8888);
                finishPhoto(bmp, rot, mir, z, "Photo nette enregistrée (" + r.width + "×" + r.height
                        + ", " + r.framesUsed + " images)");
            } catch (Throwable t) {
                ui.post(() -> toast("Photo nette impossible : " + t.getMessage()));
            } finally {
                ui.post(this::hideBusy);
            }
        });
    }

    private void cancelBurst() {
        ui.removeCallbacks(burstTimeout);
        burst = null;
        hideBusy();
    }

    private void showBusy(String text) {
        busyBadge.setText(text);
        busyBadge.setVisibility(View.VISIBLE);
    }

    private void hideBusy() {
        busyBadge.setVisibility(View.GONE);
    }

    private void flashScreen() {
        flash.animate().cancel();
        flash.setAlpha(0.85f);
        flash.animate().alpha(0f).setDuration(260).start();
    }

    // ------------------------------------------------------------------ vidéo

    private void toggleRecord() {
        if (cam == null || !cameraOpen) {
            toast(getString(R.string.no_camera));
            return;
        }
        if (recording || cam.isRecording()) {
            try { cam.stopRecording(); } catch (Throwable ignored) { }
            if (sound != null) sound.play(MediaActionSound.STOP_VIDEO_RECORDING);
            setRecordingUi(false);
            return;
        }
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(".mp4"));
        cv.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        if (Build.VERSION.SDK_INT >= 29) {
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Endoscope");
        }
        VideoCapture.OutputFileOptions options = new VideoCapture.OutputFileOptions.Builder(
                getContentResolver(), MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv).build();
        if (sound != null) sound.play(MediaActionSound.START_VIDEO_RECORDING);
        setRecordingUi(true);
        cam.startRecording(options, new VideoCapture.OnVideoCaptureCallback() {
            @Override
            public void onStart() {
            }

            @Override
            public void onVideoSaved(VideoCapture.OutputFileResults outputFileResults) {
                final Uri uri = outputFileResults.getSavedUri();
                ui.post(() -> {
                    setRecordingUi(false);
                    if (uri != null) {
                        lastUri = uri;
                        lastIsVideo = true;
                        prefs.edit().putString("last", uri.toString()).putBoolean("lastVideo", true).apply();
                        loadThumbAsync(uri, true);
                    }
                    toast(getString(R.string.video_saved));
                });
            }

            @Override
            public void onError(int videoCaptureError, String message, Throwable cause) {
                ui.post(() -> {
                    setRecordingUi(false);
                    toast("Vidéo : " + message);
                });
            }
        });
    }

    private final Runnable recTick = new Runnable() {
        @Override
        public void run() {
            if (!recording) return;
            long s = (System.currentTimeMillis() - recStart) / 1000;
            recBadge.setText(String.format(Locale.US, "REC  %02d:%02d", s / 60, s % 60));
            ui.postDelayed(this, 500);
        }
    };

    private void setRecordingUi(boolean on) {
        recording = on;
        btnRecord.setBackgroundResource(on ? R.drawable.bg_rec_on : R.drawable.bg_rec);
        recBadge.setVisibility(on ? View.VISIBLE : View.GONE);
        btnQuality.setEnabled(!on);
        btnQuality.setAlpha(on ? 0.4f : 1f);
        ui.removeCallbacks(recTick);
        if (on) {
            recStart = System.currentTimeMillis();
            recTick.run();
        }
    }

    // ------------------------------------------------------------------ galerie

    private void openLast() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            if (lastUri != null) {
                i.setDataAndType(lastUri, lastIsVideo ? "video/*" : "image/*");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else {
                i.setType("image/*");
                i.setData(MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
            }
            startActivity(i);
        } catch (Throwable t) {
            toast("Aucune photo pour l'instant");
        }
    }

    private void restoreLastThumb() {
        String s = prefs.getString("last", null);
        if (s == null) return;
        lastUri = Uri.parse(s);
        lastIsVideo = prefs.getBoolean("lastVideo", false);
        loadThumbAsync(lastUri, lastIsVideo);
    }

    private void loadThumbAsync(final Uri uri, final boolean video) {
        io.execute(() -> {
            Bitmap b = null;
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    b = getContentResolver().loadThumbnail(uri, new android.util.Size(160, 160), null);
                } else if (!video) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inSampleSize = 8;
                    b = BitmapFactory.decodeStream(getContentResolver().openInputStream(uri), null, o);
                }
            } catch (Throwable ignored) {
                // fichier supprimé entre-temps : on garde l'icône par défaut
            }
            final Bitmap fb = b;
            if (fb != null) ui.post(() -> setThumb(fb));
        });
    }

    private void setThumb(Bitmap b) {
        thumb.setPadding(0, 0, 0, 0);
        thumb.setImageBitmap(b);
        thumb.setClipToOutline(true);
        thumb.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 22f);
            }
        });
    }

    // ------------------------------------------------------------------ réglages image

    private void toggleSheet() {
        if (sheet.getVisibility() == View.VISIBLE) hideSheet();
        else showSheet();
    }

    private void showSheet() {
        if (cam == null || !cameraOpen) {
            toast(getString(R.string.no_camera));
            return;
        }
        int h = findViewById(R.id.root).getHeight();
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        android.view.ViewGroup.LayoutParams slp = sheetScroll.getLayoutParams();
        slp.height = Math.round(h * (landscape ? 0.55f : 0.40f));
        sheetScroll.setLayoutParams(slp);
        sheet.setVisibility(View.VISIBLE);
        sheet.setTranslationY(sheet.getHeight() > 0 ? sheet.getHeight() : 600);
        sheet.animate().translationY(0).setDuration(220).start();
        buildSheet();
    }

    private void buildSheet() {
        if (cam == null) return;
        imgCtl.buildInto(ctlList, cam.getUVCControl(), () -> {
            ctlList.removeAllViews();
            TextView t = new TextView(this);
            t.setText("Cette caméra ne propose pas de réglages image.");
            t.setTextColor(0x99F3F5F7);
            t.setPadding(0, 16, 0, 16);
            ctlList.addView(t);
        });
    }

    private void hideSheet() {
        if (sheet == null || sheet.getVisibility() != View.VISIBLE) return;
        sheet.animate().translationY(sheet.getHeight()).setDuration(180)
                .withEndAction(() -> sheet.setVisibility(View.GONE)).start();
    }

    @Override
    public void onBackPressed() {
        if (sheet.getVisibility() == View.VISIBLE) {
            hideSheet();
            return;
        }
        super.onBackPressed();
    }

    /** Boutons volume (ou bouton photo du câble s'il passe par là) = photo. */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (cameraOpen && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_CAMERA || keyCode == KeyEvent.KEYCODE_FOCUS)) {
            if (event.getRepeatCount() == 0) takePhoto();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (cameraOpen && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_CAMERA || keyCode == KeyEvent.KEYCODE_FOCUS)) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    // ------------------------------------------------------------------ qualité

    private void showQualityDialog() {
        if (cam == null || !cameraOpen) {
            toast(getString(R.string.no_camera));
            return;
        }
        List<Size> all = cam.getSupportedSizeList();
        if (all == null || all.isEmpty()) {
            toast("Aucune résolution disponible");
            return;
        }
        // une seule entrée par résolution, MJPEG en priorité (plus fluide)
        final List<Size> sizes = new ArrayList<>();
        for (Size s : all) {
            int found = -1;
            for (int i = 0; i < sizes.size(); i++) {
                if (sizes.get(i).width == s.width && sizes.get(i).height == s.height) found = i;
            }
            if (found < 0) sizes.add(s);
            else if (s.type == UVCCamera.UVC_VS_FRAME_MJPEG) sizes.set(found, s);
        }
        Collections.sort(sizes, (a, b) -> (b.width * b.height) - (a.width * a.height));
        String[] labels = new String[sizes.size()];
        int checked = -1;
        for (int i = 0; i < sizes.size(); i++) {
            Size s = sizes.get(i);
            labels[i] = s.width + " × " + s.height + "   " + qualityName(s.width, s.height);
            if (s.width == vw && s.height == vh) checked = i;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.quality)
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    applySize(sizes.get(which));
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private static String qualityName(int w, int h) {
        int p = Math.min(w, h);
        if (p >= 1080) return "Full HD";
        if (p >= 720) return "HD";
        if (p >= 480) return "SD";
        return "";
    }

    private void updateQualityLabel() {
        if (!cameraOpen) {
            btnQuality.setText("—");
            return;
        }
        int p = Math.min(vw, vh);
        btnQuality.setText(p + "p");
    }

    // ------------------------------------------------------------------ diagnostic USB

    private void showUsbDiagnostic() {
        UsbManager um = (UsbManager) getSystemService(USB_SERVICE);
        StringBuilder sb = new StringBuilder();
        int count = 0;
        if (um != null) {
            for (UsbDevice d : um.getDeviceList().values()) {
                count++;
                boolean uvc = false;
                Set<String> classes = new LinkedHashSet<>();
                for (int i = 0; i < d.getInterfaceCount(); i++) {
                    UsbInterface it = d.getInterface(i);
                    if (it.getInterfaceClass() == 14) uvc = true;
                    classes.add(className(it.getInterfaceClass()));
                }
                String name = null;
                try { name = d.getProductName(); } catch (Throwable ignored) { }
                if (name == null || name.trim().isEmpty()) name = "Appareil USB";
                sb.append(name.trim()).append('\n')
                        .append(String.format(Locale.US, "VID %04X  ·  PID %04X", d.getVendorId(), d.getProductId())).append('\n')
                        .append("Type : ").append(classes.isEmpty() ? "inconnu" : android.text.TextUtils.join(", ", classes)).append('\n')
                        .append(uvc ? "✓ Caméra UVC compatible" : "✗ Pas une caméra UVC standard").append("\n\n");
            }
        }
        if (count == 0) {
            sb.append("Aucun appareil USB détecté.\n\n")
                    .append("• Enfonce bien la prise USB-C (essaie aussi dans l'autre sens).\n")
                    .append("• Sur certains Xiaomi, l'OTG doit être activé : Paramètres › Paramètres supplémentaires › OTG.\n")
                    .append("• Enlève la coque si elle gêne la prise.");
        } else {
            sb.append(cameraOpen ? "Caméra active : " + vw + " × " + vh : "Caméra non ouverte pour l'instant.");
        }
        AlertDialog dlg = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(getString(R.string.diag))
                .setMessage(sb.toString())
                .setPositiveButton("OK", null)
                .show();
        TextView msg = dlg.findViewById(android.R.id.message);
        if (msg != null) msg.setTextIsSelectable(true);
    }

    private static String className(int c) {
        switch (c) {
            case 1: return "Audio";
            case 2: case 10: return "Série";
            case 3: return "HID";
            case 6: return "Image";
            case 8: return "Stockage";
            case 9: return "Hub";
            case 14: return "Vidéo (UVC)";
            case 255: return "Propriétaire";
            default: return "Classe " + c;
        }
    }

    // ------------------------------------------------------------------ états d'écran

    private void showWaiting(String status, int color) {
        setStatus(status, color);
        emptyState.setVisibility(View.VISIBLE);
        bottomBar.setAlpha(0.45f);
        updateQualityLabel();
        layoutPreview();
    }

    private void showLive() {
        setStatus(getString(R.string.status_live) + "  ·  " + vw + "×" + vh, COLOR_LIVE);
        emptyState.setVisibility(View.GONE);
        bottomBar.setAlpha(1f);
        updateQualityLabel();
    }

    private void setStatus(String text, int color) {
        statusText.setText(text);
        statusDot.setBackgroundTintList(ColorStateList.valueOf(color));
    }

    private void updateToolState() {
        rotLabel.setText(rotation + "°");
        btnRotate.setBackgroundResource(rotation != 0 ? R.drawable.bg_icon_on : R.drawable.bg_icon);
        btnMirror.setBackgroundResource(mirror ? R.drawable.bg_icon_on : R.drawable.bg_icon);
        if (btnStack != null) btnStack.setBackgroundResource(stackMode ? R.drawable.bg_icon_on : R.drawable.bg_icon);
    }

    private void toast(String s) {
        Toast t = Toast.makeText(this, s, Toast.LENGTH_SHORT);
        t.show();
    }
}
