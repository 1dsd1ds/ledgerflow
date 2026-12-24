package cn.ledgerflow;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

final class Csv {
    record Line(String merchant, String ref, String txn, Rules.Payment payment) {}
    private static final Pattern ID = Pattern.compile("[A-Z0-9][A-Z0-9_-]{0,47}");
    private static final Pattern MONEY = Pattern.compile("[1-9][0-9]{0,11}");
    static String requireTxn(String txn){
        if(!ID.matcher(txn).matches()) throw new IllegalArgumentException("交易号格式无效");
        return txn;
    }
    static List<Line> read(String kind,String input) {
        String header = switch(kind) {
            case "LOCAL" -> "merchant_id,order_id,txn_id,type,amount_fen,status";
            case "CHANNEL" -> "row_id,merchant_id,txn_id,type,amount_fen,status";
            default -> throw new IllegalArgumentException("账单类型无效");
        };
        var rows = input.replaceFirst("^\uFEFF","").lines().limit(50002).toList();
        if (rows.size()<2 || rows.size()>50001 || !rows.getFirst().equals(header))
            throw new IllegalArgumentException("请检查 CSV 表头和内容，单批支持 1 至 50000 行");
        return IntStream.range(1,rows.size()).mapToObj(i -> parse(rows.get(i), i+1, kind.equals("LOCAL"))).toList();
    }

    private static Line parse(String row, int index, boolean local) {
        var v = row.split(",",7);
        if (v.length != 6 || !Set.of("M01","M02").contains(v[local?0:1])
                || !ID.matcher(v[local?1:0]).matches() || !ID.matcher(v[2]).matches()
                || !Set.of("PAY","REFUND").contains(v[3]) || !MONEY.matcher(v[4]).matches()
                || !Set.of("SUCCESS","FAILED").contains(v[5]))
            throw new IllegalArgumentException("第 "+index+" 行字段格式有误");
        return new Line(v[local?0:1], v[local?1:0], v[2], new Rules.Payment(v[3],Long.parseLong(v[4]),v[5]));
    }
}
