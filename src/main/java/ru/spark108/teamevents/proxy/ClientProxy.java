package ru.spark108.teamevents.proxy;

import ru.spark108.teamevents.client.ClientUi;
import ru.spark108.teamevents.network.EventNetwork;

public final class ClientProxy extends CommonProxy {
    @Override
    public void install(EventNetwork network) {
        ClientUi.install(network);
    }
}
