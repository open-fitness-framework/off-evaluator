package org.openfitnessframework.off.evaluator.fetch;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

/** Resolves a host name to its addresses; injected so tests can point names at local servers. */
@FunctionalInterface
public interface HostResolver {

  /** The system resolver. */
  HostResolver SYSTEM = host -> List.of(InetAddress.getAllByName(host));

  /**
   * Resolves a host.
   *
   * @param host a host name or an IP literal without brackets
   * @return every address, at least one
   * @throws UnknownHostException if the host cannot be resolved
   */
  List<InetAddress> resolve(String host) throws UnknownHostException;
}
