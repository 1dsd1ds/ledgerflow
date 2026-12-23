package cn.ledgerflow;
import java.util.List;

final class Rules {
    record Payment(String type, long amount, String status) {}
    static String classify(Payment local, List<Payment> channel) {
        if (channel.isEmpty()) return "LOCAL_ONLY";
        var first = channel.getFirst();
        if (channel.stream().anyMatch(p -> !first.equals(p))) return "CHANNEL_CONFLICT";
        if (local == null) return "CHANNEL_ONLY";
        if (!local.type().equals(first.type())) return "TYPE_DIFF";
        if (!local.status().equals(first.status())) return "STATUS_DIFF";
        return local.amount() == first.amount() ? "MATCH" : "AMOUNT_DIFF";
    }
}
