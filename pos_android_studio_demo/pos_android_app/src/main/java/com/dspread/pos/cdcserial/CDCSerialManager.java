package com.dspread.pos.cdcserial;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.serialport.SerialPort;
import android.serialport.SerialPortFinder;

import com.dspread.pos.utils.TRACE;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/**
 * Opens the Android device's CDC serial port (USB host side, e.g. /dev/ttyACM0)
 * and keeps reading amount data sent by an external peripheral.
 *
 * Reference implementation: D:\Paggo CDC CDCPortManager. The port is opened
 * automatically when the app starts and is reopened automatically when the
 * peripheral is plugged in later. Independent of the POS SDK.
 */
public class CDCSerialManager {

    /** Called on the main thread with an amount in cents. */
    public interface AmountListener {
        void onAmountReceived(long amountCents);
    }

    private static final int BAUD_RATE = 115200;
    private static final long REOPEN_DELAY_MS = 1000L;
    private static final long IDLE_PARSE_DELAY_MS = 300L;
    private static final long SCREEN_WAKE_HOLD_MS = 3000L;

    private static volatile CDCSerialManager instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile Context appContext;
    private PowerManager.WakeLock cpuWakeLock;
    private final StringBuilder dataBuffer = new StringBuilder();
    private volatile AmountListener listener;
    private volatile boolean running;
    private SerialPort serialPort;
    private InputStream inputStream;
    private Thread readThread;

    private final Runnable idleParseTask = this::flushToken;

    private CDCSerialManager() {
    }

    public static CDCSerialManager getInstance() {
        if (instance == null) {
            synchronized (CDCSerialManager.class) {
                if (instance == null) {
                    instance = new CDCSerialManager();
                }
            }
        }
        return instance;
    }

    /** Registers the amount callback. Set null to unregister. */
    public void setListener(AmountListener listener) {
        this.listener = listener;
    }

    /** Opens the CDC port and starts reading. Safe to call multiple times. */
    public synchronized void start(Context context) {
        if (running) {
            return;
        }
        if (context != null) {
            appContext = context.getApplicationContext();
        }
        running = true;
        acquireCpuWakeLock();
        readThread = new Thread(this::readLoop, "CdcSerialReader");
        readThread.start();
        TRACE.i("CDC serial manager started");
    }

    /** Stops reading and releases the CPU wake lock. */
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        closePort();
        if (readThread != null) {
            readThread.interrupt();
            readThread = null;
        }
        releaseCpuWakeLock();
        TRACE.i("CDC serial manager stopped");
    }

    /**
     * The reader thread is blocked on read(). Without a partial wake lock the
     * CPU suspends when the screen turns off, so CDC bytes sent by the host sit
     * unread in the driver buffer until something else wakes the device.
     */
    @SuppressLint("WakelockTimeout")
    private void acquireCpuWakeLock() {
        if (appContext == null || cpuWakeLock != null) {
            return;
        }
        try {
            PowerManager powerManager = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            if (powerManager == null) {
                return;
            }
            cpuWakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Dspread:CDCSerialCpu");
            cpuWakeLock.setReferenceCounted(false);
            cpuWakeLock.acquire();
            TRACE.i("CDC serial CPU wake lock acquired");
        } catch (Exception e) {
            cpuWakeLock = null;
            TRACE.e("CDC serial CPU wake lock failed: " + e.getMessage());
        }
    }

    private void releaseCpuWakeLock() {
        try {
            if (cpuWakeLock != null && cpuWakeLock.isHeld()) {
                cpuWakeLock.release();
            }
        } catch (Exception e) {
            TRACE.e("CDC serial CPU wake lock release failed: " + e.getMessage());
        } finally {
            cpuWakeLock = null;
        }
    }

    private void readLoop() {
        while (running) {
            if (!openPort()) {
                sleep(REOPEN_DELAY_MS);
                continue;
            }
            byte[] buffer = new byte[256];
            while (running && serialPort != null) {
                InputStream stream = inputStream;
                if (stream == null) {
                    break;
                }
                try {
                    int length = stream.read(buffer);
                    if (length > 0) {
                        onData(new String(buffer, 0, length));
                    }
                } catch (IOException e) {
                    break; // peripheral unplugged or port closed, reopen below
                }
            }
            closePort();
            if (running) {
                sleep(REOPEN_DELAY_MS);
            }
        }
    }

    private boolean openPort() {
        try {
            String path = "/dev/ttyGS0";
            File device = new File(path);
            // 8N1. The library itself retries a su chmod when the node is not
            // readable/writable by the app.
            serialPort = new SerialPort(device, BAUD_RATE, 0, 0, 0, 0);
            inputStream = serialPort.getInputStream();
            TRACE.i("CDC serial port opened: " + path);
            return true;
        } catch (Exception e) {
            TRACE.e("CDC serial port open failed: " + e.getMessage());
            closePort();
            return false;
        }
    }

    /** Returns the first CDC-style serial node found on the device. */
    private String findCdcPortPath() {
        try {
            String[] paths = new SerialPortFinder().getAllDevicesPath();
            if (paths == null) {
                return null;
            }
            for (String path : paths) {
                if (path.contains("ttyACM") || path.contains("ttyUSB") || path.contains("ttyGS0")) {
                    return path;
                }
            }
        } catch (Exception e) {
            TRACE.e("CDC serial port scan failed: " + e.getMessage());
        }
        return null;
    }

    private void onData(String data) {
        mainHandler.post(() -> {
            if (!running || data == null || data.isEmpty()) {
                return;
            }
            wakeScreenIfOff();
            mainHandler.removeCallbacks(idleParseTask);
            for (char c : data.toCharArray()) {
                if (c == '\r' || c == '\n') {
                    flushToken();
                } else if (c >= ' ' && c <= '~') {
                    dataBuffer.append(c);
                } else {
                    dataBuffer.setLength(0);
                }
            }
            if (dataBuffer.length() > 0) {
                // Frames without a trailing delimiter are flushed after an idle gap.
                mainHandler.postDelayed(idleParseTask, IDLE_PARSE_DELAY_MS);
            }
        });
    }

    /** Turns the screen back on when CDC data arrives while it is off. */
    private void wakeScreenIfOff() {
        if (appContext == null) {
            return;
        }
        try {
            PowerManager powerManager = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            if (powerManager == null || powerManager.isInteractive()) {
                return;
            }
            TRACE.i("CDC serial data received while screen off, waking screen");
            // SCREEN_BRIGHT_WAKE_LOCK + ACQUIRE_CAUSES_WAKEUP is deprecated on
            // newer APIs but still the most compatible way to turn the panel
            // on from a non-activity context on POS firmware.
            acquireScreenWakeLock(powerManager);
        } catch (Exception e) {
            TRACE.e("CDC serial wake screen failed: " + e.getMessage());
        }
    }

    @SuppressWarnings("deprecation")
    private void acquireScreenWakeLock(PowerManager powerManager) {
        try {
            PowerManager.WakeLock screenLock = powerManager.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "Dspread:CDCSerialScreen");
            screenLock.setReferenceCounted(false);
            screenLock.acquire(SCREEN_WAKE_HOLD_MS);
        } catch (Exception e) {
            TRACE.e("CDC serial screen wake lock failed: " + e.getMessage());
        }
    }

    private void flushToken() {
        if (dataBuffer.length() == 0) {
            return;
        }
        String token = dataBuffer.toString();
        dataBuffer.setLength(0);
        long amountCents = parseAmountCents(token);
        if (amountCents > 0 && listener != null) {
            TRACE.i("CDC serial amount received: " + amountCents);
            listener.onAmountReceived(amountCents);
        }
    }

    /**
     * Parses an amount token into cents. "100" means 100 cents, "1.00" means
     * 1 yuan (max 2 decimals). Currency symbols and grouping commas are stripped.
     */
    private long parseAmountCents(String token) {
        StringBuilder digits = new StringBuilder();
        for (char c : token.toCharArray()) {
            if (c == '.' || (c >= '0' && c <= '9')) {
                digits.append(c);
            }
        }
        String value = digits.toString();
        if (value.isEmpty() || value.length() > 12) {
            return 0L;
        }
        try {
            int dot = value.indexOf('.');
            if (dot < 0) {
                return Long.parseLong(value);
            }
            String yuan = value.substring(0, dot);
            String decimal = value.substring(dot + 1);
            if (yuan.isEmpty() || decimal.length() > 2 || value.indexOf('.', dot + 1) >= 0) {
                return 0L;
            }
            long cents = Long.parseLong(yuan) * 100;
            if (decimal.length() == 1) {
                return cents + Long.parseLong(decimal) * 10;
            }
            return cents + Long.parseLong(decimal);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private void closePort() {
        try {
            if (inputStream != null) {
                inputStream.close();
            }
            if (serialPort != null) {
                serialPort.close();
            }
        } catch (Exception ignored) {
        } finally {
            inputStream = null;
            serialPort = null;
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
