package com.winlator.alsaserver;

import com.winlator.xconnector.ConnectedClient;
import com.winlator.xconnector.ConnectionHandler;

public class ALSAClientConnectionHandler implements ConnectionHandler {
    public static volatile int connectionCount;
    private final ALSAClient.Options options;

    public ALSAClientConnectionHandler(ALSAClient.Options options) {
        this.options = options;
    }

    @Override
    public void handleNewConnection(ConnectedClient client) {
        connectionCount++;
        com.winlator.d2.D2Trace.log("audio: client connected (#" + connectionCount + ")");
        client.setTag(new ALSAClient(options));
    }

    @Override
    public void handleConnectionShutdown(ConnectedClient client) {
        com.winlator.d2.D2Trace.log("audio: client disconnected (hasTag=" + (client.getTag() != null) + ")");
        if (client.getTag() != null) ((ALSAClient)client.getTag()).release();
    }
}
