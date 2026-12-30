package io.pennyproof.server;

import com.google.protobuf.ByteString;
import com.google.protobuf.UnsafeByteOperations;
import io.pennyproof.core.log.Entry;
import io.pennyproof.core.raft.Message;
import io.pennyproof.server.proto.Append;
import io.pennyproof.server.proto.AppendReply;
import io.pennyproof.server.proto.LogEntry;
import io.pennyproof.server.proto.PeerMessage;
import io.pennyproof.server.proto.Snapshot;
import io.pennyproof.server.proto.VoteReply;
import io.pennyproof.server.proto.VoteRequest;

/** Turns the protocol's messages into protobuf and back. */
final class Wire {
    private Wire() {}

    static PeerMessage write(int from, Message message) {
        PeerMessage.Builder out = PeerMessage.newBuilder().setFrom(from);
        switch (message) {
            case Message.VoteRequest m -> out.setVoteRequest(VoteRequest.newBuilder().setTerm(m.term())
                    .setTrial(m.trial()).setLastIndex(m.lastIndex()).setLastTerm(m.lastTerm()));
            case Message.VoteReply m -> out.setVoteReply(VoteReply.newBuilder().setTerm(m.term()).setTrial(m.trial())
                    .setGranted(m.granted()));
            case Message.Append m -> {
                Append.Builder append = Append.newBuilder().setTerm(m.term()).setPrevIndex(m.prevIndex())
                        .setPrevTerm(m.prevTerm()).setCommitIndex(m.commitIndex()).setRound(m.round());
                for (Entry e : m.entries()) {
                    append.addEntries(LogEntry.newBuilder().setIndex(e.index()).setTerm(e.term())
                            .setData(bytes(e.data())));
                }
                out.setAppend(append);
            }
            case Message.AppendReply m -> out.setAppendReply(AppendReply.newBuilder().setTerm(m.term())
                    .setSuccess(m.success()).setIndex(m.index()).setRound(m.round()));
            case Message.Snapshot m -> out.setSnapshot(Snapshot.newBuilder().setTerm(m.term())
                    .setLastIndex(m.lastIndex()).setLastTerm(m.lastTerm()).setState(bytes(m.state()))
                    .setRound(m.round()));
        }
        return out.build();
    }

    /** Without copying: entries are never changed once made. */
    private static ByteString bytes(byte[] data) {
        return UnsafeByteOperations.unsafeWrap(data);
    }

    static Message read(PeerMessage in) {
        return switch (in.getKindCase()) {
            case VOTE_REQUEST -> {
                VoteRequest m = in.getVoteRequest();
                yield new Message.VoteRequest(m.getTerm(), m.getTrial(), m.getLastIndex(), m.getLastTerm());
            }
            case VOTE_REPLY -> {
                VoteReply m = in.getVoteReply();
                yield new Message.VoteReply(m.getTerm(), m.getTrial(), m.getGranted());
            }
            case APPEND -> {
                Append m = in.getAppend();
                yield new Message.Append(m.getTerm(), m.getPrevIndex(), m.getPrevTerm(), m.getEntriesList().stream()
                        .map(e -> new Entry(e.getIndex(), e.getTerm(), e.getData().toByteArray())).toList(),
                        m.getCommitIndex(), m.getRound());
            }
            case APPEND_REPLY -> {
                AppendReply m = in.getAppendReply();
                yield new Message.AppendReply(m.getTerm(), m.getSuccess(), m.getIndex(), m.getRound());
            }
            case SNAPSHOT -> {
                Snapshot m = in.getSnapshot();
                yield new Message.Snapshot(m.getTerm(), m.getLastIndex(), m.getLastTerm(), m.getState().toByteArray(),
                        m.getRound());
            }
            case KIND_NOT_SET -> throw new IllegalArgumentException("empty message");
        };
    }
}
