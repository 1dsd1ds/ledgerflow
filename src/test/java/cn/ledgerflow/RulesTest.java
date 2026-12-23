package cn.ledgerflow;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static cn.ledgerflow.Rules.*;

class RulesTest {
    private final Payment pay = new Payment("PAY", 1373, "SUCCESS");
    @Test void statusBeforeAmountAndNoSummingDuplicatePayments() {
        assertEquals("STATUS_DIFF", classify(pay, List.of(new Payment("PAY", 1400, "FAILED"))));
        assertEquals("MATCH", classify(pay, List.of(pay, pay)));
        assertEquals("TYPE_DIFF", classify(pay, List.of(new Payment("REFUND", 1373,"SUCCESS"))));
        assertEquals("CHANNEL_CONFLICT", classify(pay, List.of(pay,new Payment("PAY", 1,"SUCCESS"))));
    }
    @Test void parsesBomAndRejectsBadInput() {
        var header = "\ufeffmerchant_id,order_id,txn_id,type,amount_fen,status\r\n";
        assertEquals("T1", Csv.read("LOCAL",header+"M01,O1,T1,PAY,7,SUCCESS").getFirst().txn());
        for(String row: List.of("", "M03,O1,T1,PAY,7,SUCCESS","M01,O1,T1,PAY,0,SUCCESS",
            "M01,O1,T1,PAY,8.0,SUCCESS","M01,O1,T1,OTHER,7,SUCCESS","M01,O1,T1,PAY,7,OOPS",
            "M01,O1,=A,PAY,7,SUCCESS","M01,O1,T1,PAY,7","M01,O1,T1,PAY,-1,SUCCESS")) {
            assertThrows(IllegalArgumentException.class, () -> Csv.read("LOCAL",header+row));
        }
        assertThrows(IllegalArgumentException.class, () -> Csv.read("CHANNEL",header));
    }
}
