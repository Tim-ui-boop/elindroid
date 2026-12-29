package com.winlator.xserver.extensions;

import android.util.SparseBooleanArray;

import com.winlator.xconnector.XInputStream;
import com.winlator.xconnector.XOutputStream;
import com.winlator.xserver.XClient;
import com.winlator.xserver.XServer;
import com.winlator.xserver.errors.BadFence;
import com.winlator.xserver.errors.BadIdChoice;
import com.winlator.xserver.errors.BadImplementation;
import com.winlator.xserver.errors.BadMatch;
import com.winlator.xserver.errors.XRequestError;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

public class SyncExtension extends Extension {
    private static final long AWAIT_FENCE_TIMEOUT_NS = 50_000_000L; // 50 ms cap so single epoll thread cannot hang forever
    public static volatile long createFenceCalls;
    public static volatile long triggerFenceCalls;
    public static volatile long awaitFenceCalls;
    public static volatile long awaitFenceTimeouts;
    private final SparseBooleanArray fences = new SparseBooleanArray();

    private static abstract class ClientOpcodes {
        private static final byte CREATE_FENCE = 14;
        private static final byte TRIGGER_FENCE = 15;
        private static final byte RESET_FENCE = 16;
        private static final byte DESTROY_FENCE = 17;
        private static final byte AWAIT_FENCE = 19;
    }

    public SyncExtension(XServer xServer, byte majorOpcode) {
        super(xServer, majorOpcode);
    }

    @Override
    public String getName() {
        return "SYNC";
    }

    @Override
    public byte getErrorCount() {
        return 1;
    }

    public void setTriggered(int id) {
        synchronized (fences) {
            if (fences.indexOfKey(id) >= 0) fences.put(id, true);
        }
    }

    private boolean isAnyTriggered(int[] ids) throws XRequestError {
        synchronized (fences) {
            for (int id : ids) {
                if (fences.indexOfKey(id) < 0) throw new BadFence(id);
                if (fences.get(id)) return true;
            }
            return false;
        }
    }

    private void createFence(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int id;
        boolean initiallyTriggered;
        synchronized (fences) {
            inputStream.skip(4);
            id = inputStream.readInt();

            if (fences.indexOfKey(id) >= 0) throw new BadIdChoice(id);

            initiallyTriggered = inputStream.readByte() == 1;
            inputStream.skip(3);

            fences.put(id, initiallyTriggered);
        }
        long n = ++createFenceCalls;
        if (n <= 5) com.winlator.d2.D2Trace.log("sync: createFence #" + n + " id=" + id + " trig=" + initiallyTriggered);
    }

    private void triggerFence(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int id;
        synchronized (fences) {
            id = inputStream.readInt();
            if (fences.indexOfKey(id) < 0) throw new BadFence(id);
            fences.put(id, true);
        }
        long n = ++triggerFenceCalls;
        if (n <= 5) com.winlator.d2.D2Trace.log("sync: triggerFence #" + n + " id=" + id);
    }

    private void resetFence(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        synchronized (fences) {
            int id = inputStream.readInt();
            if (fences.indexOfKey(id) < 0) throw new BadFence(id);

            boolean triggered = fences.get(id);
            if (!triggered) throw new BadMatch();

            fences.put(id, false);
        }
    }

    private void destroyFence(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        synchronized (fences) {
            int id = inputStream.readInt();
            if (fences.indexOfKey(id) < 0) throw new BadFence(id);
            fences.delete(id);
        }
    }

    private void awaitFence(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int length = client.getRemainingRequestLength();
        int[] ids = new int[length / 4];
        int i = 0;

        while (length != 0) {
            ids[i++] = inputStream.readInt();
            length -= 4;
        }

        long n = ++awaitFenceCalls;
        if (n <= 5) com.winlator.d2.D2Trace.log("sync: awaitFence #" + n + " count=" + ids.length + " first=" + (ids.length > 0 ? ids[0] : 0));

        long deadline = System.nanoTime() + AWAIT_FENCE_TIMEOUT_NS;
        int busyWaitIter = 0;
        while (!isAnyTriggered(ids)) {
            if (System.nanoTime() >= deadline) {
                long to = ++awaitFenceTimeouts;
                if (to <= 5) com.winlator.d2.D2Trace.log("sync: awaitFence TIMEOUT #" + to + " first=" + (ids.length > 0 ? ids[0] : 0));
                break;
            }
            try {
                if (busyWaitIter++ < 500) {
                    Thread.yield();
                }
                else TimeUnit.MICROSECONDS.sleep(100);
            }
            catch (InterruptedException e) {
                break;
            }
        }
    }

    @Override
    public void handleRequest(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int opcode = client.getRequestData();
        switch (opcode) {
            case ClientOpcodes.CREATE_FENCE :
                createFence(client, inputStream, outputStream);
                break;
            case ClientOpcodes.TRIGGER_FENCE:
                triggerFence(client, inputStream, outputStream);
                break;
            case ClientOpcodes.RESET_FENCE:
                resetFence(client, inputStream, outputStream);
                break;
            case ClientOpcodes.DESTROY_FENCE:
                destroyFence(client, inputStream, outputStream);
                break;
            case ClientOpcodes.AWAIT_FENCE:
                awaitFence(client, inputStream, outputStream);
                break;
            default:
                throw new BadImplementation();
        }
    }
}
