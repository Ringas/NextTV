package com.nexttv.core.tv
import com.nexttv.core.data.Channel
import org.junit.Assert.*
import org.junit.Test
class ZapPolicyTest {
 private fun ch(id: String) = Channel(id, "name-$id", "", "", "g", "http://x/$id", "s", number = id.filter { it.isDigit() }.toIntOrNull() ?: 0)
 private val a = ch("a1"); private val b = ch("b2"); private val c = ch("c3"); private val all = listOf(a, b, c)

 @Test fun walksTheDirectionalListFirst(){ assertEquals(b, zapCandidate(listOf(b, c), all, "a", { false })) }
 @Test fun skipsPreloaderBlockedChannel(){ assertEquals(c, zapCandidate(listOf(b, c), all, "a", { it.id == "b2" })) }
 @Test fun blockedChannelIsUsedWhenNothingElseAhead(){ assertEquals(b, zapCandidate(listOf(b), all, "a", { it.id == "b2" })) }
 @Test fun emptyDirectionWrapsToStartOfLineup(){ assertEquals(a, zapCandidate(emptyList(), all, "c", { false })) }
 @Test fun wrapSkipsCurrentChannel(){ assertEquals(a, zapCandidate(emptyList(), all, "a", { false })) }
 @Test fun singleChannelLineupKeepsCurrent(){ assertNull(zapCandidate(emptyList(), listOf(a), "a1", { false })) }
 @Test fun onePressAlwaysMovesWhenAlternativeExists(){
  var id = "a1"
  var presses = 0
  while (presses < 6) {
   val next = zapCandidate(all.filter { it.id != id }.sortedBy { it.number }, all, id, { false }) ?: break
   assertNotEquals(id, next.id)
   id = next.id; presses++
  }
  assertEquals(6, presses)
 }
}
