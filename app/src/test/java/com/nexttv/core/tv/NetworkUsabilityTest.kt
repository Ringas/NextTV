package com.nexttv.core.tv
import org.junit.Assert.*
import org.junit.Test

class NetworkUsabilityTest {
 @Test fun noActiveNetworkIsOffline(){ assertFalse(localNetworkUsable(false, 1, listOf("192.168.9.102"))) }
 @Test fun networkWithoutTransportIsOffline(){ assertFalse(localNetworkUsable(true, 0, listOf("192.168.9.102"))) }
 @Test fun networkWithoutAddressIsOffline(){ assertFalse(localNetworkUsable(true, 1, emptyList())) }
 @Test fun linkLocalOnlyMeansNoAddress(){

  assertFalse(localNetworkUsable(true, 1, listOf("169.254.13.7")))
  assertFalse(localNetworkUsable(true, 1, listOf("fe80::1%wlan0")))
 }
 @Test fun lanAddressIsEnough(){
  assertTrue(localNetworkUsable(true, 1, listOf("192.168.9.102")))
  assertTrue(localNetworkUsable(true, 1, listOf("10.0.0.7")))
 }
 @Test fun lanSurvivesWhenAnotherAddressIsUsable(){
  assertTrue(localNetworkUsable(true, 2, listOf("169.254.1.1", "192.168.9.102")))
 }
 @Test fun addressZoneIndexIsIgnored(){ assertFalse(isUsableAddress("fe80::1%eth0")); assertTrue(isUsableAddress("2408:8000::1")) }
 @Test fun blankAddressIsUnusable(){ assertFalse(isUsableAddress("  ")) }
}