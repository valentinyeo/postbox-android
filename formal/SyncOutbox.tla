---------------------------- MODULE SyncOutbox ----------------------------
(***************************************************************************)
(* Postbox Android sync model.                                             *)
(* Hub connection lifecycle, SSE Last-Event-ID replay and Reset resync,   *)
(* outbox retries keyed by client_id, and local archive / hibernate flags *)
(* that a Hub resync must never overwrite.                                 *)
(***************************************************************************)
EXTENDS Naturals, Sequences, FiniteSets

CONSTANTS Chats, ClientIds, MaxEventId, Retention, MaxAttempts

OutboxPhases == {"none", "pending", "inflight", "uncertain", "confirmed", "held"}

VARIABLES
    conn,
    hubHead,
    hubLog,
    hubVersion,
    lastEventId,
    cacheVersion,
    archivedLocal,
    hibernated,
    outbox,
    attempts,
    hubSeen,
    hubDelivered

vars == <<conn, hubHead, hubLog, hubVersion, lastEventId, cacheVersion,
          archivedLocal, hibernated, outbox, attempts, hubSeen, hubDelivered>>

hubVars == <<hubHead, hubLog, hubVersion>>
syncVars == <<lastEventId, cacheVersion>>
localVars == <<archivedLocal, hibernated>>
sendVars == <<outbox, attempts, hubSeen, hubDelivered>>

TypeOK ==
    /\ conn \in {"offline", "connecting", "live"}
    /\ hubHead \in 0..MaxEventId
    /\ hubLog \in Seq(Chats) /\ Len(hubLog) = hubHead
    /\ hubVersion \in [Chats -> 0..MaxEventId]
    /\ lastEventId \in 0..MaxEventId
    /\ cacheVersion \in [Chats -> 0..MaxEventId]
    /\ archivedLocal \in [Chats -> BOOLEAN]
    /\ hibernated \in [Chats -> BOOLEAN]
    /\ outbox \in [ClientIds -> OutboxPhases]
    /\ attempts \in [ClientIds -> 0..MaxAttempts]
    /\ hubSeen \subseteq ClientIds
    /\ hubDelivered \in [ClientIds -> 0..MaxAttempts]

Init ==
    /\ conn = "offline"
    /\ hubHead = 0
    /\ hubLog = <<>>
    /\ hubVersion = [c \in Chats |-> 0]
    /\ lastEventId = 0
    /\ cacheVersion = [c \in Chats |-> 0]
    /\ archivedLocal = [c \in Chats |-> FALSE]
    /\ hibernated = [c \in Chats |-> FALSE]
    /\ outbox = [m \in ClientIds |-> "none"]
    /\ attempts = [m \in ClientIds |-> 0]
    /\ hubSeen = {}
    /\ hubDelivered = [m \in ClientIds |-> 0]

HubEvent(c) ==
    /\ hubHead < MaxEventId
    /\ hubHead' = hubHead + 1
    /\ hubLog' = Append(hubLog, c)
    /\ hubVersion' = [hubVersion EXCEPT ![c] = @ + 1]
    /\ UNCHANGED <<conn, syncVars, localVars, sendVars>>

Connect ==
    /\ conn = "offline"
    /\ conn' = "connecting"
    /\ UNCHANGED <<hubVars, syncVars, localVars, sendVars>>

OldestReplayable == IF hubHead > Retention THEN hubHead - Retention ELSE 0

Resume ==
    /\ conn = "connecting"
    /\ lastEventId >= OldestReplayable
    /\ conn' = "live"
    /\ lastEventId' = IF lastEventId < OldestReplayable THEN OldestReplayable ELSE lastEventId
    /\ UNCHANGED <<hubVars, cacheVersion, localVars, sendVars>>

Reset ==
    /\ conn = "connecting"
    /\ lastEventId < OldestReplayable
    /\ conn' = "live"
    /\ cacheVersion' = hubVersion
    /\ lastEventId' = hubHead
    /\ UNCHANGED <<hubVars, localVars, sendVars>>

SafetyPoll ==
    /\ conn = "live"
    /\ cacheVersion' = [c \in Chats |-> IF cacheVersion[c] < hubVersion[c] THEN hubVersion[c] ELSE cacheVersion[c]]
    /\ UNCHANGED <<conn, hubVars, lastEventId, localVars, sendVars>>

DeliverEvent ==
    /\ conn = "live"
    /\ lastEventId < hubHead
    /\ LET c == hubLog[lastEventId + 1] IN
        cacheVersion' = [cacheVersion EXCEPT ![c] = hubVersion[c]]
    /\ lastEventId' = lastEventId + 1
    /\ UNCHANGED <<conn, hubVars, localVars, sendVars>>

Drop ==
    /\ conn \in {"connecting", "live"}
    /\ conn' = "offline"
    /\ outbox' = [m \in ClientIds |-> IF outbox[m] = "inflight" THEN "uncertain" ELSE outbox[m]]
    /\ UNCHANGED <<hubVars, syncVars, localVars, attempts, hubSeen, hubDelivered>>

Enqueue(m) ==
    /\ outbox[m] = "none"
    /\ outbox' = [outbox EXCEPT ![m] = "pending"]
    /\ UNCHANGED <<conn, hubVars, syncVars, localVars, attempts, hubSeen, hubDelivered>>

SendAttempt(m) ==
    /\ conn = "live"
    /\ outbox[m] \in {"pending", "uncertain"}
    /\ attempts[m] < MaxAttempts
    /\ outbox' = [outbox EXCEPT ![m] = "inflight"]
    /\ attempts' = [attempts EXCEPT ![m] = @ + 1]
    /\ UNCHANGED <<conn, hubVars, syncVars, localVars, hubSeen, hubDelivered>>

HubAccepts(m) ==
    /\ hubSeen' = hubSeen \cup {m}
    /\ hubDelivered' = [hubDelivered EXCEPT ![m] = IF m \in hubSeen THEN @ ELSE @ + 1]

SendConfirmed(m) ==
    /\ outbox[m] = "inflight"
    /\ HubAccepts(m)
    /\ outbox' = [outbox EXCEPT ![m] = "confirmed"]
    /\ UNCHANGED <<conn, hubVars, syncVars, localVars, attempts>>

ReplyLost(m) ==
    /\ outbox[m] = "inflight"
    /\ HubAccepts(m)
    /\ outbox' = [outbox EXCEPT ![m] = "uncertain"]
    /\ UNCHANGED <<conn, hubVars, syncVars, localVars, attempts>>

RequestLost(m) ==
    /\ outbox[m] = "inflight"
    /\ outbox' = [outbox EXCEPT ![m] = "uncertain"]
    /\ UNCHANGED <<conn, hubVars, syncVars, localVars, attempts, hubSeen, hubDelivered>>

Hold(m) ==
    /\ outbox[m] \in {"pending", "uncertain"}
    /\ attempts[m] = MaxAttempts
    /\ outbox' = [outbox EXCEPT ![m] = "held"]
    /\ UNCHANGED <<conn, hubVars, syncVars, localVars, attempts, hubSeen, hubDelivered>>

ArchiveLocal(c, flag) ==
    /\ archivedLocal' = [archivedLocal EXCEPT ![c] = flag]
    /\ UNCHANGED <<conn, hubVars, syncVars, hibernated, sendVars>>

Hibernate(c, flag) ==
    /\ hibernated' = [hibernated EXCEPT ![c] = flag]
    /\ UNCHANGED <<conn, hubVars, syncVars, archivedLocal, sendVars>>

Next ==
    \/ \E c \in Chats : HubEvent(c)
    \/ Connect
    \/ Resume
    \/ Reset
    \/ SafetyPoll
    \/ DeliverEvent
    \/ Drop
    \/ \E m \in ClientIds :
        \/ Enqueue(m)
        \/ SendAttempt(m)
        \/ SendConfirmed(m)
        \/ ReplyLost(m)
        \/ RequestLost(m)
        \/ Hold(m)
    \/ \E c \in Chats, flag \in BOOLEAN :
        \/ ArchiveLocal(c, flag)
        \/ Hibernate(c, flag)

Spec == Init /\ [][Next]_vars

InboxChats == {c \in Chats : ~archivedLocal[c] /\ ~hibernated[c]}

CursorNeverAhead == lastEventId <= hubHead

CacheNeverAheadOfHub == \A c \in Chats : cacheVersion[c] <= hubVersion[c]

CaughtUpMeansConsistent ==
    (conn = "live" /\ lastEventId = hubHead) => cacheVersion = hubVersion

SendsAreIdempotent == \A m \in ClientIds : hubDelivered[m] <= 1

ConfirmedWasDelivered == \A m \in ClientIds : outbox[m] = "confirmed" => m \in hubSeen

DeliveredWasAttempted == \A m \in ClientIds : m \in hubSeen => attempts[m] >= 1

LocallyHiddenNeverInInbox ==
    \A c \in Chats : (archivedLocal[c] \/ hibernated[c]) => c \notin InboxChats

Invariants ==
    /\ TypeOK
    /\ CursorNeverAhead
    /\ CacheNeverAheadOfHub
    /\ CaughtUpMeansConsistent
    /\ SendsAreIdempotent
    /\ ConfirmedWasDelivered
    /\ DeliveredWasAttempted
    /\ LocallyHiddenNeverInInbox

CursorMonotonic == [][lastEventId' >= lastEventId]_vars

SyncKeepsLocalFlags ==
    [][(Reset \/ Resume \/ DeliverEvent \/ SafetyPoll) => UNCHANGED localVars]_vars

ConfirmedIsFinal ==
    [][\A m \in ClientIds : outbox[m] = "confirmed" => outbox'[m] = "confirmed"]_vars
=============================================================================
