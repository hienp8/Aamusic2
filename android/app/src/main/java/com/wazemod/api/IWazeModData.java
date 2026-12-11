package com.wazemod.api;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * Binder proxy for Waze Mod (com.waze) and Wyn Mod (com.wynauto.wyn) shared traffic data services.
 */
public interface IWazeModData extends IInterface {
    String DESCRIPTOR = "com.wazemod.api.IWazeModData";

    int getApiVersion() throws RemoteException;

    Bundle getSnapshot() throws RemoteException;

    void registerListener(IWazeModListener listener) throws RemoteException;

    void unregisterListener(IWazeModListener listener) throws RemoteException;

    abstract class Stub extends Binder implements IWazeModData {
        static final int TRANSACTION_getApiVersion = IBinder.FIRST_CALL_TRANSACTION + 1; // 2
        static final int TRANSACTION_getSnapshot = IBinder.FIRST_CALL_TRANSACTION + 2; // 3
        static final int TRANSACTION_registerListener = IBinder.FIRST_CALL_TRANSACTION + 3; // 4
        static final int TRANSACTION_unregisterListener = IBinder.FIRST_CALL_TRANSACTION + 4; // 5

        public static IWazeModData asInterface(IBinder obj) {
            if (obj == null) return null;
            IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
            if (iin instanceof IWazeModData) {
                return (IWazeModData) iin;
            }
            return new Proxy(obj);
        }

        private static class Proxy implements IWazeModData {
            private final IBinder mRemote;

            Proxy(IBinder remote) {
                mRemote = remote;
            }

            @Override
            public IBinder asBinder() {
                return mRemote;
            }

            @Override
            public int getApiVersion() throws RemoteException {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    mRemote.transact(TRANSACTION_getApiVersion, data, reply, 0);
                    reply.readException();
                    return reply.readInt();
                } finally {
                    reply.recycle();
                    data.recycle();
                }
            }

            @Override
            public Bundle getSnapshot() throws RemoteException {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    mRemote.transact(TRANSACTION_getSnapshot, data, reply, 0);
                    reply.readException();
                    return reply.readInt() != 0 ? Bundle.CREATOR.createFromParcel(reply) : null;
                } finally {
                    reply.recycle();
                    data.recycle();
                }
            }

            @Override
            public void registerListener(IWazeModListener listener) throws RemoteException {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    data.writeStrongBinder(listener != null ? listener.asBinder() : null);
                    mRemote.transact(TRANSACTION_registerListener, data, reply, 0);
                    reply.readException();
                } finally {
                    reply.recycle();
                    data.recycle();
                }
            }

            @Override
            public void unregisterListener(IWazeModListener listener) throws RemoteException {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    data.writeStrongBinder(listener != null ? listener.asBinder() : null);
                    mRemote.transact(TRANSACTION_unregisterListener, data, reply, 0);
                    reply.readException();
                } finally {
                    reply.recycle();
                    data.recycle();
                }
            }
        }
    }
}
