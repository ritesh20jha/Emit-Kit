package dev.emitkit.common.http;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/** Resolves a host name to its addresses. Production uses the JDK resolver. Tests inject a fake. */
public interface HostResolver {

  List<InetAddress> resolve(String host) throws UnknownHostException;
}
