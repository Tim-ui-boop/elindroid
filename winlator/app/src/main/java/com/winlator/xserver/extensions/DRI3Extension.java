package com.winlator.xserver.extensions;  // Modified by D2Android (changes 2026-10-09 to 2026-11-16).

import static com.winlator.xserver.XClientRequestHandler.RESPONSE_CODE_SUCCESS;

import com.winlator.core.Callback;
import com.winlator.renderer.GPUImage;
import com.winlator.renderer.Texture;
import com.winlator.sysvshm.SysVSharedMemory;
import com.winlator.xconnector.XConnectorEpoll;
import com.winlator.xconnector.XInputStream;
import com.winlator.xconnector.XOutputStream;
import com.winlator.xconnector.XStreamLock;
import com.winlator.xserver.Drawable;
import com.winlator.xserver.Pixmap;
import com.winlator.xserver.Window;
import com.winlator.xserver.XClient;
import com.winlator.xserver.XLock;
import com.winlator.xserver.XServer;
import com.winlator.xserver.errors.BadAlloc;
import com.winlator.xserver.errors.BadDrawable;
import com.winlator.xserver.errors.BadIdChoice;
import com.winlator.xserver.errors.BadImplementation;
import com.winlator.xserver.errors.BadPixmap;
import com.winlator.xserver.errors.BadWindow;
import com.winlator.xserver.errors.XRequestError;

import java.io.IOException;
import java.nio.ByteBuffer;

public class DRI3Extension extends Extension {
    public static final byte MAJOR_VERSION = 1;
    public static final byte MINOR_VERSION = 0;
    public static volatile long pixmapsCreated;
    public static volatile long openCalls;
    public static volatile long bufferFromPixmapCalls;
    public static volatile long pixmapFromBufferCalls;
    public static volatile long pixmapFromBuffersCalls;
    private final Callback<Drawable> onDestroyDrawableListener = (drawable) -> {
        ByteBuffer data = drawable.getData();
        if (data != null && !(drawable.getTexture() instanceof GPUImage)) {
            SysVSharedMemory.unmapSHMSegment(data, data.capacity());
        }
    };

    private static abstract class ClientOpcodes {
        private static final byte QUERY_VERSION = 0;
        private static final byte OPEN = 1;
        private static final byte PIXMAP_FROM_BUFFER = 2;
        private static final byte BUFFER_FROM_PIXMAP = 3;
        private static final byte PIXMAP_FROM_BUFFERS = 7;
    }

    public DRI3Extension(XServer xServer, byte majorOpcode) {
        super(xServer, majorOpcode);
    }

    @Override
    public String getName() {
        return "DRI3";
    }

    private void queryVersion(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        inputStream.skip(8);

        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte)0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(MAJOR_VERSION);
            outputStream.writeInt(MINOR_VERSION);
            outputStream.writePad(16);
        }
    }

    private void open(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int drawableId = inputStream.readInt();
        inputStream.skip(4);

        Drawable drawable = xServer.drawableManager.getDrawable(drawableId);
        if (drawable == null) throw new BadDrawable(drawableId);

        long n = ++openCalls;
        if (n <= 5) com.winlator.d2.D2Trace.log("dri3: open #" + n + " drawable=" + drawableId + " client=" + client.resourceIDBase);

        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte)0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writePad(24);
        }
    }

    private void pixmapFromBuffer(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int pixmapId = inputStream.readInt();
        int windowId = inputStream.readInt();
        int size = inputStream.readInt();
        short width = inputStream.readShort();
        short height = inputStream.readShort();
        short stride = inputStream.readShort();
        byte depth = inputStream.readByte();
        inputStream.skip(1);

        Window window = xServer.windowManager.getWindow(windowId);
        if (window == null) throw new BadWindow(windowId);

        Pixmap pixmap = xServer.pixmapManager.getPixmap(pixmapId);
        if (pixmap != null) throw new BadIdChoice(pixmapId);

        int fd = inputStream.getAncillaryFd();
        long n = ++pixmapFromBufferCalls;
        if (n <= 5) com.winlator.d2.D2Trace.log("dri3: pixmapFromBuffer #" + n + " pix=" + pixmapId + " win=" + windowId
            + " " + width + "x" + height + " stride=" + stride + " depth=" + depth + " fd=" + fd);
        pixmapFromFd(client, pixmapId, width, height, stride, 0, depth, fd, size);
    }

    private void bufferFromPixmap(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int windowId = inputStream.readInt();

        Window window = xServer.windowManager.getWindow(windowId);
        Drawable content;
        if (window == null) {
            Pixmap pixmap = xServer.pixmapManager.getPixmap(windowId);
            if (pixmap == null) throw new BadPixmap(windowId);
            content = pixmap.drawable;
        }
        else content = window.getContent();

        GPUImage texture = GPUImage.createOrObtain(xServer, content, false, true);
        short stride = texture.getStride();
        int nativeHandle = texture.getNativeHandle();

        long n = ++bufferFromPixmapCalls;
        if (n <= 5) com.winlator.d2.D2Trace.log("dri3: bufferFromPixmap #" + n + " win=" + windowId
            + " " + content.width + "x" + content.height + " stride=" + stride + " handle=" + nativeHandle
            + " ptr=" + texture.getHardwareBufferPtr());
        xServer.debugPrint("bufferFromPixmap handle "+nativeHandle+", width "+content.width+", height "+content.height+", stride "+stride);

        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte((byte)1);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeInt(stride * content.height * 4);
            outputStream.writeShort(content.width);
            outputStream.writeShort(content.height);
            outputStream.writeShort(stride);
            outputStream.writeByte((byte)32);
            outputStream.writeByte((byte)32);
            outputStream.writePad(12);
            outputStream.setAncillaryFd(nativeHandle);
        }
    }

    private void pixmapFromBuffers(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int pixmapId = inputStream.readInt();
        int windowId = inputStream.readInt();
        int numBuffers = inputStream.readUnsignedByte();
        inputStream.skip(3);
        short width = inputStream.readShort();
        short height = inputStream.readShort();
        int stride0 = inputStream.readInt();
        int offset0 = inputStream.readInt();
        int stride1 = inputStream.readInt();
        int offset1 = inputStream.readInt();
        int stride2 = inputStream.readInt();
        int offset2 = inputStream.readInt();
        int stride3 = inputStream.readInt();
        int offset3 = inputStream.readInt();
        int depth = inputStream.readUnsignedByte();
        int bpp = inputStream.readUnsignedByte();
        inputStream.skip(2);
        long modifier = inputStream.readLong();

        Window window = xServer.windowManager.getWindow(windowId);
        if (window == null) throw new BadWindow(windowId);

        Pixmap pixmap = xServer.pixmapManager.getPixmap(pixmapId);
        if (pixmap != null) throw new BadIdChoice(pixmapId);

        int fd = inputStream.getAncillaryFd();
        long fdSize = SysVSharedMemory.getFdSize(fd);
        String fdDesc = SysVSharedMemory.describeFd(fd);

        int stride = stride0;
        int offset = offset0;
        int w = width & 0xFFFF;
        int h = height & 0xFFFF;
        int bytesPerPixel = bpp >= 8 ? Math.max(1, bpp / 8) : 4;
        boolean derivedStride = false;
        if (stride <= 0 && w > 0 && h > 0) {
            int minStride = w * bytesPerPixel;
            int fallback = minStride;
            if (fdSize > offset) {
                long avail = fdSize - offset;
                long rowBytes = avail / h;
                if (rowBytes >= minStride && rowBytes <= (long)w * 16L) {
                    long aligned = rowBytes - (rowBytes % bytesPerPixel);
                    if (aligned >= minStride) fallback = (int)aligned;
                }
            }
            stride = fallback;
            derivedStride = true;
        }
        long size = (long)stride * h;
        if (fdSize > offset && size > (fdSize - offset)) {
            size = fdSize - offset;
        }

        long n = ++pixmapFromBuffersCalls;
        if (n <= 5 || derivedStride) com.winlator.d2.D2Trace.log("dri3: pixmapFromBuffers #" + n
            + " pix=" + pixmapId + " win=" + windowId
            + " nbuf=" + numBuffers + " " + w + "x" + h
            + " depth=" + depth + " bpp=" + bpp + " mod=0x" + Long.toHexString(modifier)
            + " s0=" + stride0 + " o0=" + offset0
            + " s1=" + stride1 + " o1=" + offset1
            + " s2=" + stride2 + " o2=" + offset2
            + " s3=" + stride3 + " o3=" + offset3
            + " useStride=" + stride + (derivedStride ? "(derived)" : "")
            + " useSize=" + size
            + " fd=" + fd + " fdSize=" + fdSize + " fdDesc=" + fdDesc);
        pixmapFromFd(client, pixmapId, width, height, stride, offset, (byte)depth, fd, size, fdSize, fdDesc);
    }

    private void pixmapFromFd(XClient client, int pixmapId, short width, short height, int stride, int offset, byte depth, int fd, long size) throws IOException, XRequestError {
        pixmapFromFd(client, pixmapId, width, height, stride, offset, depth, fd, size, -1, "");
    }

    private void pixmapFromFd(XClient client, int pixmapId, short width, short height, int stride, int offset, byte depth, int fd, long size, long fdSize, String fdDesc) throws IOException, XRequestError {
        try {
            if (fd < 0 || width <= 0 || height <= 0) {
                com.winlator.d2.D2Trace.log("dri3: pixmapFromFd invalid args pix=" + pixmapId
                    + " " + width + "x" + height + " stride=" + stride + " off=" + offset
                    + " size=" + size + " fd=" + fd + " fdSize=" + fdSize + " fdDesc=" + fdDesc);
                throw new BadAlloc();
            }

            // Leegao/GameNative bionic-vulkan-wrapper sends AHardwareBuffer handles via a Unix
            // socketpair (drm_modifier=1255). Those fds are AF_UNIX sockets, not mmap'able files
            // (mmap returns ENODEV). Receive the AHardwareBuffer directly instead.
            if (GPUImage.isUnixSocketFd(fd)) {
                Drawable drawable = xServer.drawableManager.createDrawable(pixmapId, width, height, depth);
                if (drawable == null) throw new BadAlloc();
                GPUImage gpuImage = GPUImage.fromUnixSocket(drawable, fd);
                if (gpuImage == null) {
                    int ahbErr = GPUImage.getLastRecvAhbError();
                    com.winlator.d2.D2Trace.log("dri3: recvAHB FAILED err=" + ahbErr + " pix=" + pixmapId
                        + " " + width + "x" + height + " stride=" + stride + " depth=" + depth
                        + " fd=" + fd + " fdDesc=" + fdDesc);
                    xServer.drawableManager.removeDrawable(pixmapId);
                    throw new BadAlloc();
                }
                drawable.setData(null);
                final Texture released = drawable.setTexture(gpuImage);
                if (released != null) xServer.getRenderer().xServerView.queueEvent(released::destroy);
                xServer.pixmapManager.createPixmap(drawable);
                pixmapsCreated++;
                long n = pixmapsCreated;
                if (n <= 8) {
                    com.winlator.d2.D2Trace.log("dri3: imported AHB #" + n + " pix=" + pixmapId
                        + " " + GPUImage.describeHardwareBuffer(gpuImage.getHardwareBufferPtr())
                        + " fd=" + fd + " fdDesc=" + fdDesc);
                }
                return;
            }

            if (stride <= 0 || size <= 0) {
                com.winlator.d2.D2Trace.log("dri3: pixmapFromFd invalid stride/size pix=" + pixmapId
                    + " " + width + "x" + height + " stride=" + stride + " off=" + offset
                    + " size=" + size + " fd=" + fd + " fdSize=" + fdSize + " fdDesc=" + fdDesc);
                throw new BadAlloc();
            }
            ByteBuffer buffer = SysVSharedMemory.mapSHMSegment(fd, size, offset, true);
            if (buffer == null) {
                int err = SysVSharedMemory.getLastMapErrno();
                long actualSize = fdSize >= 0 ? fdSize : SysVSharedMemory.getFdSize(fd);
                String desc = (fdDesc != null && !fdDesc.isEmpty()) ? fdDesc : SysVSharedMemory.describeFd(fd);
                com.winlator.d2.D2Trace.log("dri3: mmap FAILED errno=" + err + " pix=" + pixmapId
                    + " " + width + "x" + height + " stride=" + stride + " off=" + offset
                    + " size=" + size + " depth=" + depth
                    + " fd=" + fd + " fdSize=" + actualSize + " fdDesc=" + desc);
                throw new BadAlloc();
            }

            short totalWidth = (short)(stride / 4);
            if (totalWidth <= 0) totalWidth = width;
            Drawable drawable = xServer.drawableManager.createDrawable(pixmapId, totalWidth, height, depth);
            drawable.setData(buffer);
            final Texture released = drawable.setTexture(null);
            if (released != null) xServer.getRenderer().xServerView.queueEvent(released::destroy);
            drawable.setOnDestroyListener(onDestroyDrawableListener);
            xServer.pixmapManager.createPixmap(drawable);
            pixmapsCreated++;
        }
        finally {
            if (fd >= 0) XConnectorEpoll.closeFd(fd);
        }
    }

    @Override
    public void handleRequest(XClient client, XInputStream inputStream, XOutputStream outputStream) throws IOException, XRequestError {
        int opcode = client.getRequestData();
        switch (opcode) {
            case ClientOpcodes.QUERY_VERSION :
                queryVersion(client, inputStream, outputStream);
                break;
            case ClientOpcodes.OPEN :
                try (XLock lock = xServer.lock(XServer.Lockable.DRAWABLE_MANAGER)) {
                    open(client, inputStream, outputStream);
                }
                break;
            case ClientOpcodes.PIXMAP_FROM_BUFFER:
                try (XLock lock = xServer.lock(XServer.Lockable.WINDOW_MANAGER, XServer.Lockable.PIXMAP_MANAGER, XServer.Lockable.DRAWABLE_MANAGER)) {
                    pixmapFromBuffer(client, inputStream, outputStream);
                }
                break;
            case ClientOpcodes.BUFFER_FROM_PIXMAP:
                try (XLock lock = xServer.lock(XServer.Lockable.WINDOW_MANAGER, XServer.Lockable.DRAWABLE_MANAGER)) {
                    bufferFromPixmap(client, inputStream, outputStream);
                }
                break;
            case ClientOpcodes.PIXMAP_FROM_BUFFERS:
                try (XLock lock = xServer.lock(XServer.Lockable.WINDOW_MANAGER, XServer.Lockable.PIXMAP_MANAGER, XServer.Lockable.DRAWABLE_MANAGER)) {
                    pixmapFromBuffers(client, inputStream, outputStream);
                }
                break;
            default:
                throw new BadImplementation();
        }
    }
}
