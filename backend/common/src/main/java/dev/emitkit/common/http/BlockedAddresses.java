package dev.emitkit.common.http;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

/**
 * The address ranges that a spec URL fetch must never connect to: loopback, private, link-local,
 * cloud metadata, NAT64 and 6to4 (which can embed a private IPv4 address), multicast and reserved
 * ranges. IPv4-mapped IPv6 addresses are checked against the IPv4 table.
 */
public final class BlockedAddresses {

  private static final List<Cidr> IPV4 =
      parse(
          "0.0.0.0/8", // this network, includes 0.0.0.0
          "10.0.0.0/8", // private
          "100.64.0.0/10", // carrier-grade NAT
          "127.0.0.0/8", // loopback
          "169.254.0.0/16", // link-local, includes 169.254.169.254 (cloud metadata)
          "172.16.0.0/12", // private
          "192.0.0.0/24", // IETF protocol assignments
          "192.168.0.0/16", // private
          "198.18.0.0/15", // benchmarking
          "224.0.0.0/4", // multicast
          "240.0.0.0/4" // reserved, includes 255.255.255.255
          );

  // No row for ::ffff:0:0/96 (IPv4-mapped): isBlocked unwraps it via isIpv4Mapped and checks IPV4.
  private static final List<Cidr> IPV6 =
      parse(
          "::/128", // unspecified
          "::1/128", // loopback
          "64:ff9b::/96", // NAT64, can embed a private IPv4 address
          "2002::/16", // 6to4, can embed a private IPv4 address
          "::/96", // IPv4-compatible (deprecated), can embed a private IPv4 address
          "64:ff9b:1::/48", // local-use NAT64
          "2001::/32", // Teredo, embeds an IPv4 address
          "fec0::/10", // site-local (deprecated)
          "fc00::/7", // unique local, includes fd00:ec2::254 (AWS IPv6 metadata)
          "fe80::/10", // link-local
          "ff00::/8" // multicast
          );

  private BlockedAddresses() {}

  /**
   * Returns true when the address falls in a blocked range. An IPv4-mapped IPv6 address is checked
   * as the IPv4 address it wraps. The check is a pure function of the address bytes and does no DNS
   * lookups.
   */
  public static boolean isBlocked(InetAddress address) {
    byte[] bytes = address.getAddress();
    if (bytes.length == 16 && isIpv4Mapped(bytes)) {
      bytes = Arrays.copyOfRange(bytes, 12, 16);
    }
    List<Cidr> table = bytes.length == 4 ? IPV4 : IPV6;
    for (Cidr cidr : table) {
      if (cidr.contains(bytes)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isIpv4Mapped(byte[] bytes) {
    for (int i = 0; i < 10; i++) {
      if (bytes[i] != 0) {
        return false;
      }
    }
    return bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff;
  }

  private static List<Cidr> parse(String... cidrs) {
    return Arrays.stream(cidrs).map(BlockedAddresses::parseCidr).toList();
  }

  private static Cidr parseCidr(String cidr) {
    String[] parts = cidr.split("/");
    try {
      // The literal form never triggers a DNS lookup.
      byte[] network = InetAddress.getByName(parts[0]).getAddress();
      return new Cidr(network, Integer.parseInt(parts[1]));
    } catch (UnknownHostException e) {
      throw new IllegalStateException("invalid blocked range: " + cidr, e);
    }
  }

  /** A network in one address family: the first {@code prefixBits} bits of {@code network}. */
  private record Cidr(byte[] network, int prefixBits) {

    boolean contains(byte[] address) {
      if (address.length != network.length) {
        return false;
      }
      int wholeBytes = prefixBits / 8;
      for (int i = 0; i < wholeBytes; i++) {
        if (network[i] != address[i]) {
          return false;
        }
      }
      int remainingBits = prefixBits % 8;
      if (remainingBits == 0) {
        return true;
      }
      int mask = (0xFF << (8 - remainingBits)) & 0xFF;
      return (network[wholeBytes] & mask) == (address[wholeBytes] & mask);
    }
  }
}
