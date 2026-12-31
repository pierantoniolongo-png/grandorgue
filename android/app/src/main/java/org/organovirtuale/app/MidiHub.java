// Opens every MIDI input device (USB) and delivers complete messages.
// A USB device can also be read directly (UsbMidiDirect) when the Android
// MIDI service opens it but passes no data, as happens with some interfaces
// on recent Android versions.
// License GPL-2.0 or later.
package org.organovirtuale.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.usb.UsbDevice;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

public final class MidiHub {
  /** Receives complete MIDI channel messages */
  public interface Listener {
    void onMidi(String device, int status, int data1, int data2);
  }

  /** Receives the raw bytes of every port, for the MIDI monitor */
  public interface RawListener {
    void onBytes(String device, byte[] data, int offset, int count);
  }

  private static MidiHub sInstance;

  private final MidiManager mManager;
  private final Handler mHandler;
  private final SharedPreferences mDirectPrefs;
  private final UsbMidiDirect mDirect;
  private final Map<Integer, MidiDevice> mDevices = new HashMap<>();
  private final Map<Integer, List<String>> mNames = new HashMap<>();
  private final Map<Integer, String> mStates = new HashMap<>();
  private final Map<Integer, MidiDeviceInfo> mInfos = new HashMap<>();
  private final Map<String, Framer> mFramers = new ConcurrentHashMap<>();
  private final Map<String, AtomicLong> mByteCounts = new ConcurrentHashMap<>();
  private final CopyOnWriteArrayList<Listener> mListeners = new CopyOnWriteArrayList<>();
  private final CopyOnWriteArrayList<RawListener> mRawListeners = new CopyOnWriteArrayList<>();

  public static synchronized MidiHub get(Context context) {
    if (sInstance == null) sInstance = new MidiHub(context.getApplicationContext());
    return sInstance;
  }

  private MidiHub(Context context) {
    mManager = (MidiManager) context.getSystemService(Context.MIDI_SERVICE);
    mDirectPrefs = context.getSharedPreferences("usbdirect", Context.MODE_PRIVATE);

    HandlerThread thread = new HandlerThread("midi");

    thread.start();
    mHandler = new Handler(thread.getLooper());
    mDirect = new UsbMidiDirect(context, mHandler, this::feedDirect, this::onDirectState);
    if (mManager != null) {
      mManager.registerDeviceCallback(
          new MidiManager.DeviceCallback() {
            @Override
            public void onDeviceAdded(MidiDeviceInfo info) {
              open(info);
            }

            @Override
            public void onDeviceRemoved(MidiDeviceInfo info) {
              UsbDevice usb = usbDevice(info);

              // claiming the interfaces for the direct reading can make the
              // system drop the MIDI device although the USB device is still
              // there: the direct reading goes on (an unplugged device is
              // stopped by UsbMidiDirect itself)
              if (usb != null && mDirect.isActive(usb)) return;
              close(info);
            }
          },
          mHandler);
      mHandler.post(
          () -> {
            for (MidiDeviceInfo info : mManager.getDevices()) open(info);
          });
    }
  }

  public boolean isAvailable() {
    return mManager != null;
  }

  /** Opens devices the system already knows but that were missed by the callback */
  public void rescan() {
    if (mManager != null)
      mHandler.post(
          () -> {
            for (MidiDeviceInfo info : mManager.getDevices()) open(info);
          });
  }

  public void addListener(Listener l) {
    mListeners.addIfAbsent(l);
  }

  public void removeListener(Listener l) {
    mListeners.remove(l);
  }

  public void addRawListener(RawListener l) {
    mRawListeners.addIfAbsent(l);
  }

  public void removeRawListener(RawListener l) {
    mRawListeners.remove(l);
  }

  /** Names of the connected input ports */
  public synchronized List<String> deviceNames() {
    List<String> result = new ArrayList<>();

    for (List<String> names : mNames.values()) result.addAll(names);
    return result;
  }

  private static UsbDevice usbDevice(MidiDeviceInfo info) {
    Object device = info.getProperties().get(MidiDeviceInfo.PROPERTY_USB_DEVICE);

    return device instanceof UsbDevice ? (UsbDevice) device : null;
  }

  private static String directKey(UsbDevice device) {
    return device.getVendorId() + ":" + device.getProductId();
  }

  /** The USB MIDI devices that can be read directly */
  public synchronized List<MidiDeviceInfo> usbDevices() {
    List<MidiDeviceInfo> result = new ArrayList<>();

    for (MidiDeviceInfo info : mInfos.values())
      if (info.getType() == MidiDeviceInfo.TYPE_USB && usbDevice(info) != null) result.add(info);
    return result;
  }

  public static String nameOf(MidiDeviceInfo info) {
    return deviceName(info);
  }

  public boolean isDirect(MidiDeviceInfo info) {
    UsbDevice device = usbDevice(info);

    return device != null && mDirectPrefs.getBoolean(directKey(device), false);
  }

  /** Switches a USB device between the Android MIDI service and the direct USB reading */
  public void setDirect(MidiDeviceInfo info, boolean isDirect) {
    UsbDevice device = usbDevice(info);

    if (device != null) {
      mDirectPrefs.edit().putBoolean(directKey(device), isDirect).apply();
      mHandler.post(
          () -> {
            close(info);
            open(info);
          });
    }
  }

  /** Every MIDI device the system knows, with its ports, its state and the bytes received */
  public synchronized List<String> describeDevices() {
    List<String> result = new ArrayList<>();

    if (mManager != null)
      for (MidiDeviceInfo info : mInfos.values()) {
        int type = info.getType();
        String kind = type == MidiDeviceInfo.TYPE_USB ? "USB" : type == MidiDeviceInfo.TYPE_BLUETOOTH ? "Bluetooth" : "virtuale";
        String state = mStates.get(info.getId());
        long nBytes = 0;
        List<String> names = mNames.get(info.getId());

        if (names != null)
          for (String n : names) {
            AtomicLong count = mByteCounts.get(n);

            nBytes += count == null ? 0 : count.get();
          }
        result.add(
            deviceName(info) + " (" + kind + ", " + info.getOutputPortCount() + " porte): "
                + (info.getOutputPortCount() == 0 ? "non invia note" : state == null ? "non aperto" : state)
                + ", ricevuti " + nBytes + " byte");
      }
    return result;
  }

  private static String deviceName(MidiDeviceInfo info) {
    Bundle p = info.getProperties();
    String name = p.getString(MidiDeviceInfo.PROPERTY_NAME);

    if (name == null || name.isEmpty()) name = p.getString(MidiDeviceInfo.PROPERTY_PRODUCT);
    if (name == null || name.isEmpty()) name = "MIDI " + info.getId();
    return name;
  }

  /** The port names of a device, the same in both modes so the learned assignments stay valid */
  private static String portName(MidiDeviceInfo info, int portNumber) {
    return info.getOutputPortCount() > 1 ? deviceName(info) + " #" + (portNumber + 1) : deviceName(info);
  }

  private Framer framer(String name) {
    Framer f = mFramers.get(name);

    if (f == null) {
      f = new Framer(name);
      mFramers.put(name, f);
    }
    return f;
  }

  private void open(final MidiDeviceInfo info) {
    synchronized (this) {
      mInfos.put(info.getId(), info);
    }
    if (info.getOutputPortCount() == 0) return;
    synchronized (this) {
      if (mDevices.containsKey(info.getId())) return;
    }

    UsbDevice usb = usbDevice(info);

    if (usb != null && isDirect(info)) {
      synchronized (this) {
        if (!mStates.containsKey(info.getId()))
          mStates.put(info.getId(), "modalità USB diretta: in attesa del permesso");
      }
      mDirect.start(info.getId(), usb, info.getOutputPortCount(), cable -> portName(info, cable));
      return;
    }
    synchronized (this) {
      mDevices.put(info.getId(), null);
      mStates.put(info.getId(), "apertura in corso");
    }
    mManager.openDevice(
        info,
        device -> {
          if (device == null) {
            synchronized (MidiHub.this) {
              mDevices.remove(info.getId());
              mStates.put(info.getId(), "apertura non riuscita");
            }
            return;
          }

          List<String> names = new ArrayList<>();

          for (MidiDeviceInfo.PortInfo port : info.getPorts()) {
            if (port.getType() != MidiDeviceInfo.PortInfo.TYPE_OUTPUT) continue;

            MidiOutputPort out = device.openOutputPort(port.getPortNumber());

            if (out == null) continue;

            String name = portName(info, port.getPortNumber());

            out.connect(framer(name));
            names.add(name);
          }
          synchronized (MidiHub.this) {
            mDevices.put(info.getId(), device);
            mNames.put(info.getId(), names);
            mStates.put(info.getId(), names.isEmpty() ? "nessuna porta aperta" : "aperto");
          }
        },
        mHandler);
  }

  private void close(MidiDeviceInfo info) {
    MidiDevice device;

    synchronized (this) {
      device = mDevices.remove(info.getId());
      mNames.remove(info.getId());
      mStates.remove(info.getId());
    }

    UsbDevice usb = usbDevice(info);

    if (usb != null) mDirect.stop(usb.getDeviceName());
    if (device != null) {
      try {
        device.close();
      } catch (IOException ignored) {
        // already gone
      }
    }
  }

  /** Called by the direct USB reading with the bytes of one cable */
  private void feedDirect(String name, byte[] data, int offset, int count) {
    framer(name).onSend(data, offset, count, 0);
  }

  /** Called by the direct USB reading when a device is opened or fails */
  private void onDirectState(int id, String state, List<String> names) {
    synchronized (this) {
      if (names != null) mNames.put(id, names);
      mStates.put(id, state);
    }
  }

  private void dispatch(String device, int status, int d1, int d2) {
    for (Listener l : mListeners) l.onMidi(device, status, d1, d2);
  }

  /** Splits the byte stream of one port into messages (running status aware) */
  private final class Framer extends MidiReceiver {
    private final String mName;
    private final AtomicLong mCount;
    private int mRunning = 0;
    private int mNData = 0;
    private int mNeeded = 0;
    private final int[] mData = new int[2];
    private boolean mIsSysex = false;

    Framer(String name) {
      mName = name;
      mCount = new AtomicLong();
      mByteCounts.put(name, mCount);
    }

    private int lengthFor(int status) {
      int hi = status & 0xF0;

      if (hi == 0xC0 || hi == 0xD0) return 1;
      if (hi < 0xF0) return 2;
      if (status == 0xF1 || status == 0xF3) return 1;
      if (status == 0xF2) return 2;
      return 0;
    }

    @Override
    public synchronized void onSend(byte[] msg, int offset, int count, long timestamp) {
      mCount.addAndGet(count);
      for (RawListener l : mRawListeners) l.onBytes(mName, msg, offset, count);
      for (int i = offset; i < offset + count; i++) {
        int b = msg[i] & 0xFF;

        if (b >= 0xF8) continue; // real time messages
        if (b == 0xF0) {
          mIsSysex = true;
          continue;
        }
        if (b == 0xF7) {
          mIsSysex = false;
          continue;
        }
        if (mIsSysex) {
          if (b < 0x80) continue;
          mIsSysex = false;
        }
        if (b >= 0x80) {
          mRunning = b;
          mNData = 0;
          mNeeded = lengthFor(b);
          if (b >= 0xF0) mRunning = 0;
          continue;
        }
        if (mRunning == 0) continue;
        mData[mNData++] = b;
        if (mNData >= mNeeded) {
          dispatch(mName, mRunning, mData[0], mNeeded > 1 ? mData[1] : 0);
          mNData = 0;
        }
      }
    }
  }
}
