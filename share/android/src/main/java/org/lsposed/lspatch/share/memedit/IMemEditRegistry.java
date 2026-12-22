/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: aidl -I/storage/emulated/0/projects/lspatch/share/android/src/main/aidl -o/storage/emulated/0/projects/lspatch/share/android/src/main/java /storage/emulated/0/projects/lspatch/share/android/src/main/aidl/org/lsposed/lspatch/share/memedit/IMemEditRegistry.aidl
 *
 * DO NOT CHECK THIS FILE INTO A CODE TREE (e.g. git, etc..).
 * ALWAYS GENERATE THIS FILE FROM UPDATED AIDL COMPILER
 * AS A BUILD INTERMEDIATE ONLY. THIS IS NOT SOURCE CODE.
 */
package org.lsposed.lspatch.share.memedit;
/** Manager-side registry tracking live bridged target apps for the :gg overlay process. */
public interface IMemEditRegistry extends android.os.IInterface
{
  /** Default implementation for IMemEditRegistry. */
  public static class Default implements org.lsposed.lspatch.share.memedit.IMemEditRegistry
  {
    @Override public java.util.List<org.lsposed.lspatch.share.memedit.MemEditTargetInfo> listTargets() throws android.os.RemoteException
    {
      return null;
    }
    @Override public org.lsposed.lspatch.share.memedit.IMemEditAgent acquireAgent(int pid) throws android.os.RemoteException
    {
      return null;
    }
    @Override public void registerListener(org.lsposed.lspatch.share.memedit.IMemEditRegistryListener listener) throws android.os.RemoteException
    {
    }
    @Override public void unregisterListener(org.lsposed.lspatch.share.memedit.IMemEditRegistryListener listener) throws android.os.RemoteException
    {
    }
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements org.lsposed.lspatch.share.memedit.IMemEditRegistry
  {
    /** Construct the stub and attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an org.lsposed.lspatch.share.memedit.IMemEditRegistry interface,
     * generating a proxy if needed.
     */
    public static org.lsposed.lspatch.share.memedit.IMemEditRegistry asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof org.lsposed.lspatch.share.memedit.IMemEditRegistry))) {
        return ((org.lsposed.lspatch.share.memedit.IMemEditRegistry)iin);
      }
      return new org.lsposed.lspatch.share.memedit.IMemEditRegistry.Stub.Proxy(obj);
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
        case TRANSACTION_listTargets:
        {
          java.util.List<org.lsposed.lspatch.share.memedit.MemEditTargetInfo> _result = this.listTargets();
          reply.writeNoException();
          _Parcel.writeTypedList(reply, _result, android.os.Parcelable.PARCELABLE_WRITE_RETURN_VALUE);
          break;
        }
        case TRANSACTION_acquireAgent:
        {
          int _arg0;
          _arg0 = data.readInt();
          org.lsposed.lspatch.share.memedit.IMemEditAgent _result = this.acquireAgent(_arg0);
          reply.writeNoException();
          reply.writeStrongInterface(_result);
          break;
        }
        case TRANSACTION_registerListener:
        {
          org.lsposed.lspatch.share.memedit.IMemEditRegistryListener _arg0;
          _arg0 = org.lsposed.lspatch.share.memedit.IMemEditRegistryListener.Stub.asInterface(data.readStrongBinder());
          this.registerListener(_arg0);
          reply.writeNoException();
          break;
        }
        case TRANSACTION_unregisterListener:
        {
          org.lsposed.lspatch.share.memedit.IMemEditRegistryListener _arg0;
          _arg0 = org.lsposed.lspatch.share.memedit.IMemEditRegistryListener.Stub.asInterface(data.readStrongBinder());
          this.unregisterListener(_arg0);
          reply.writeNoException();
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements org.lsposed.lspatch.share.memedit.IMemEditRegistry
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
      @Override public java.util.List<org.lsposed.lspatch.share.memedit.MemEditTargetInfo> listTargets() throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        java.util.List<org.lsposed.lspatch.share.memedit.MemEditTargetInfo> _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          boolean _status = mRemote.transact(Stub.TRANSACTION_listTargets, _data, _reply, 0);
          _reply.readException();
          _result = _reply.createTypedArrayList(org.lsposed.lspatch.share.memedit.MemEditTargetInfo.CREATOR);
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public org.lsposed.lspatch.share.memedit.IMemEditAgent acquireAgent(int pid) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        org.lsposed.lspatch.share.memedit.IMemEditAgent _result;
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(pid);
          boolean _status = mRemote.transact(Stub.TRANSACTION_acquireAgent, _data, _reply, 0);
          _reply.readException();
          _result = org.lsposed.lspatch.share.memedit.IMemEditAgent.Stub.asInterface(_reply.readStrongBinder());
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
        return _result;
      }
      @Override public void registerListener(org.lsposed.lspatch.share.memedit.IMemEditRegistryListener listener) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeStrongInterface(listener);
          boolean _status = mRemote.transact(Stub.TRANSACTION_registerListener, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
      @Override public void unregisterListener(org.lsposed.lspatch.share.memedit.IMemEditRegistryListener listener) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeStrongInterface(listener);
          boolean _status = mRemote.transact(Stub.TRANSACTION_unregisterListener, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
    }
    static final int TRANSACTION_listTargets = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_acquireAgent = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);
    static final int TRANSACTION_registerListener = (android.os.IBinder.FIRST_CALL_TRANSACTION + 2);
    static final int TRANSACTION_unregisterListener = (android.os.IBinder.FIRST_CALL_TRANSACTION + 3);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "org.lsposed.lspatch.share.memedit.IMemEditRegistry";
  public java.util.List<org.lsposed.lspatch.share.memedit.MemEditTargetInfo> listTargets() throws android.os.RemoteException;
  public org.lsposed.lspatch.share.memedit.IMemEditAgent acquireAgent(int pid) throws android.os.RemoteException;
  public void registerListener(org.lsposed.lspatch.share.memedit.IMemEditRegistryListener listener) throws android.os.RemoteException;
  public void unregisterListener(org.lsposed.lspatch.share.memedit.IMemEditRegistryListener listener) throws android.os.RemoteException;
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
