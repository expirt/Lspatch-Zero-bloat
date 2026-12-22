/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: aidl -I/storage/emulated/0/projects/lspatch/share/android/src/main/aidl -o/storage/emulated/0/projects/lspatch/share/android/src/main/java /storage/emulated/0/projects/lspatch/share/android/src/main/aidl/org/lsposed/lspatch/share/memedit/IMemEditRegistryListener.aidl
 *
 * DO NOT CHECK THIS FILE INTO A CODE TREE (e.g. git, etc..).
 * ALWAYS GENERATE THIS FILE FROM UPDATED AIDL COMPILER
 * AS A BUILD INTERMEDIATE ONLY. THIS IS NOT SOURCE CODE.
 */
package org.lsposed.lspatch.share.memedit;
/** Notifies the hosted GG overlay process when bridged apps appear or exit. */
public interface IMemEditRegistryListener extends android.os.IInterface
{
  /** Default implementation for IMemEditRegistryListener. */
  public static class Default implements org.lsposed.lspatch.share.memedit.IMemEditRegistryListener
  {
    @Override public void onTargetsChanged(java.util.List<org.lsposed.lspatch.share.memedit.MemEditTargetInfo> targets) throws android.os.RemoteException
    {
    }
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements org.lsposed.lspatch.share.memedit.IMemEditRegistryListener
  {
    /** Construct the stub and attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an org.lsposed.lspatch.share.memedit.IMemEditRegistryListener interface,
     * generating a proxy if needed.
     */
    public static org.lsposed.lspatch.share.memedit.IMemEditRegistryListener asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof org.lsposed.lspatch.share.memedit.IMemEditRegistryListener))) {
        return ((org.lsposed.lspatch.share.memedit.IMemEditRegistryListener)iin);
      }
      return new org.lsposed.lspatch.share.memedit.IMemEditRegistryListener.Stub.Proxy(obj);
    }
    @Override public android.os.IBinder asBinder()
    {
      return this;
    }
    @Override public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException
    {
      java.lang.String descriptor = DESCRIPTOR;
      if (code >= android.os.IBinder.FIRST_CALL_TRANSACTION && code <= android.os.IBinder.LAST_CALL_TRANSACTION) {
        data.enforceInterface(descriptor);
      }
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(descriptor);
        return true;
      }
      switch (code)
      {
        case TRANSACTION_onTargetsChanged:
        {
          java.util.List<org.lsposed.lspatch.share.memedit.MemEditTargetInfo> _arg0;
          _arg0 = data.createTypedArrayList(org.lsposed.lspatch.share.memedit.MemEditTargetInfo.CREATOR);
          this.onTargetsChanged(_arg0);
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements org.lsposed.lspatch.share.memedit.IMemEditRegistryListener
    {
      private android.os.IBinder mRemote;
      Proxy(android.os.IBinder remote)
      {
        mRemote = remote;
      }
      @Override public android.os.IBinder asBinder()
      {
        return mRemote;
      }
      public java.lang.String getInterfaceDescriptor()
      {
        return DESCRIPTOR;
      }
      @Override public void onTargetsChanged(java.util.List<org.lsposed.lspatch.share.memedit.MemEditTargetInfo> targets) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _Parcel.writeTypedList(_data, targets, 0);
          boolean _status = mRemote.transact(Stub.TRANSACTION_onTargetsChanged, _data, null, android.os.IBinder.FLAG_ONEWAY);
        }
        finally {
          _data.recycle();
        }
      }
    }
    static final int TRANSACTION_onTargetsChanged = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "org.lsposed.lspatch.share.memedit.IMemEditRegistryListener";
  public void onTargetsChanged(java.util.List<org.lsposed.lspatch.share.memedit.MemEditTargetInfo> targets) throws android.os.RemoteException;
  /** @hide */
  static class _Parcel {
    static private <T> T readTypedObject(
        android.os.Parcel parcel,
        android.os.Parcelable.Creator<T> c) {
      if (parcel.readInt() != 0) {
          return c.createFromParcel(parcel);
      } else {
          return null;
      }
    }
    static private <T extends android.os.Parcelable> void writeTypedObject(
        android.os.Parcel parcel, T value, int parcelableFlags) {
      if (value != null) {
        parcel.writeInt(1);
        value.writeToParcel(parcel, parcelableFlags);
      } else {
        parcel.writeInt(0);
      }
    }
    static private <T extends android.os.Parcelable> void writeTypedList(
        android.os.Parcel parcel, java.util.List<T> value, int parcelableFlags) {
      if (value == null) {
        parcel.writeInt(-1);
      } else {
        int N = value.size();
        int i = 0;
        parcel.writeInt(N);
        while (i < N) {
    writeTypedObject(parcel, value.get(i), parcelableFlags);
          i++;
        }
      }
    }
  }
}
