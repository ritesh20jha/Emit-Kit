package dev.emitkit.common.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;

class BlockedAddressesTest {

  @Test
  void unspecifiedV4_blocked() {
    assertBlocked("0.0.0.0");
    assertBlocked("0.1.2.3");
  }

  @Test
  void private10_blocked() {
    assertBlocked("10.0.0.1");
    assertBlocked("10.255.255.255");
  }

  @Test
  void cgnat_blocked() {
    assertBlocked("100.64.0.1");
    assertBlocked("100.127.255.255");
  }

  @Test
  void loopbackV4_blocked() {
    assertBlocked("127.0.0.1");
  }

  @Test
  void linkLocalV4_blocked() {
    assertBlocked("169.254.1.1");
  }

  @Test
  void metadataV4_blocked() {
    assertBlocked("169.254.169.254");
  }

  @Test
  void private172_16To31_blocked() {
    assertBlocked("172.16.0.1");
    assertBlocked("172.31.255.255");
  }

  @Test
  void private172_outsideRange_allowed() {
    assertAllowed("172.15.255.255");
    assertAllowed("172.32.0.0");
  }

  @Test
  void ietfProtocol_blocked() {
    assertBlocked("192.0.0.8");
  }

  @Test
  void private192_168_blocked() {
    assertBlocked("192.168.0.1");
  }

  @Test
  void benchmark_blocked() {
    assertBlocked("198.18.0.1");
  }

  @Test
  void multicastV4_blocked() {
    assertBlocked("224.0.0.1");
  }

  @Test
  void reservedAndBroadcast_blocked() {
    assertBlocked("240.0.0.1");
    assertBlocked("255.255.255.255");
  }

  @Test
  void unspecifiedV6_blocked() {
    assertBlocked("::");
  }

  @Test
  void loopbackV6_blocked() {
    assertBlocked("::1");
  }

  @Test
  void mappedPrivate_blocked() {
    assertBlocked("::ffff:10.0.0.1");
    assertBlocked("::ffff:169.254.169.254");
  }

  @Test
  void nat64_blocked() {
    assertBlocked("64:ff9b::808:808");
    assertBlocked("64:ff9b:1::1");
  }

  @Test
  void ipv4Compatible_teredo_siteLocal_blocked() {
    assertBlocked("::10.0.0.1");
    assertBlocked("2001:0:4136:e378:8000:63bf:3fff:fdd2");
    assertBlocked("fec0::1");
  }

  @Test
  void sixToFour_blocked() {
    assertBlocked("2002:0a00:0001::");
  }

  @Test
  void uniqueLocalV6_blocked() {
    assertBlocked("fc00::1");
    assertBlocked("fd12:3456::1");
  }

  @Test
  void awsIpv6Metadata_blocked() {
    assertBlocked("fd00:ec2::254");
  }

  @Test
  void linkLocalV6_blocked() {
    assertBlocked("fe80::1");
  }

  @Test
  void multicastV6_blocked() {
    assertBlocked("ff02::1");
  }

  @Test
  void publicAddresses_allowed() {
    assertAllowed("8.8.8.8");
    assertAllowed("100.63.255.255"); // just below CGNAT
    assertAllowed("2606:4700::1111");
    assertAllowed("::ffff:8.8.8.8"); // mapped public
  }

  @Test
  void mappedInet6Address_unwrappedAndChecked() throws UnknownHostException {
    // getByName maps ::ffff:x.x.x.x to Inet4Address, so build the Inet6Address form directly.
    assertThat(BlockedAddresses.isBlocked(mappedInet6("10.0.0.1"))).isTrue();
    assertThat(BlockedAddresses.isBlocked(mappedInet6("169.254.169.254"))).isTrue();
    assertThat(BlockedAddresses.isBlocked(mappedInet6("8.8.8.8"))).isFalse();
  }

  private static InetAddress mappedInet6(String ipv4Literal) throws UnknownHostException {
    byte[] v4 = InetAddress.getByName(ipv4Literal).getAddress();
    byte[] bytes = new byte[16];
    bytes[10] = (byte) 0xff;
    bytes[11] = (byte) 0xff;
    System.arraycopy(v4, 0, bytes, 12, 4);
    InetAddress address = Inet6Address.getByAddress(null, bytes, 0);
    assertThat(address).isInstanceOf(Inet6Address.class);
    return address;
  }

  private static void assertBlocked(String literal) {
    assertThat(BlockedAddresses.isBlocked(address(literal))).as(literal).isTrue();
  }

  private static void assertAllowed(String literal) {
    assertThat(BlockedAddresses.isBlocked(address(literal))).as(literal).isFalse();
  }

  private static InetAddress address(String literal) {
    try {
      return InetAddress.getByName(literal);
    } catch (UnknownHostException e) {
      throw new IllegalArgumentException("not an IP literal: " + literal, e);
    }
  }
}
