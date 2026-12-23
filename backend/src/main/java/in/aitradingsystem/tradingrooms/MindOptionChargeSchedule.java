package in.aitradingsystem.tradingrooms;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Statutory and broker charge estimate for NSE index-option trades, applied to
 * PAPER position adjustments. Rates are as published for trades from
 * 1 April 2026; they change, so the schedule id is recorded with every receipt.
 * <ul>
 *   <li>STT 0.15% of premium, sell side (Finance Act 2026; NSE/FATAX/73524).</li>
 *   <li>Exchange transaction charge 0.03553% of premium, both sides (NSE equity
 *       options; check against NSE/FA/73061 before relying on it).</li>
 *   <li>SEBI turnover fee Rs 10 per crore (0.0001%), both sides.</li>
 *   <li>Stamp duty 0.003% of premium, buy side.</li>
 *   <li>GST 18% on brokerage, exchange charge and SEBI fee.</li>
 *   <li>Brokerage: configurable flat amount per executed order (one order per leg).</li>
 * </ul>
 * Exercise/assignment STT and physical delivery charges are not modelled here.
 */
final class MindOptionChargeSchedule {
    static final String ID="nse-index-options.2026-04-01";
    static final BigDecimal STT_SELL=new BigDecimal("0.0015");
    static final BigDecimal EXCHANGE=new BigDecimal("0.0003553");
    static final BigDecimal SEBI=new BigDecimal("0.000001");
    static final BigDecimal STAMP_BUY=new BigDecimal("0.00003");
    static final BigDecimal GST=new BigDecimal("0.18");

    private final long brokeragePerOrderPaise;
    MindOptionChargeSchedule(long brokeragePerOrderPaise){
        if(brokeragePerOrderPaise<0)throw new IllegalArgumentException("INVALID_BROKERAGE");
        this.brokeragePerOrderPaise=brokeragePerOrderPaise;
    }

    /** One executed order: premium turnover in paise, buy or sell. */
    record Trade(long premiumPaise,boolean buy) {}
    record Charges(long brokerage,long stt,long exchange,long sebi,long stamp,long gst) {
        long total(){return Math.addExact(Math.addExact(Math.addExact(brokerage,stt),Math.addExact(exchange,sebi)),Math.addExact(stamp,gst));}
    }

    Charges charges(List<Trade> trades){
        if(trades==null||trades.isEmpty())throw new IllegalArgumentException("NO_TRADES");
        BigDecimal stt=BigDecimal.ZERO,exchange=BigDecimal.ZERO,sebi=BigDecimal.ZERO,stamp=BigDecimal.ZERO;
        long brokerage=0;
        for(var t:trades){
            if(t==null||t.premiumPaise()<=0)throw new IllegalArgumentException("INVALID_PREMIUM");
            var premium=BigDecimal.valueOf(t.premiumPaise());
            brokerage=Math.addExact(brokerage,brokeragePerOrderPaise);
            exchange=exchange.add(premium.multiply(EXCHANGE));
            sebi=sebi.add(premium.multiply(SEBI));
            if(t.buy())stamp=stamp.add(premium.multiply(STAMP_BUY));
            else stt=stt.add(premium.multiply(STT_SELL));
        }
        long ex=round(exchange),se=round(sebi);
        long gst=round(BigDecimal.valueOf(brokerage).add(BigDecimal.valueOf(ex)).add(BigDecimal.valueOf(se)).multiply(GST));
        return new Charges(brokerage,round(stt),ex,se,round(stamp),gst);
    }
    /** The same total from summed premiums, for checking a stored basket against its legs. */
    long total(long orders,long boughtPaise,long soldPaise){
        long brokerage=Math.multiplyExact(brokeragePerOrderPaise,orders);
        var turnover=BigDecimal.valueOf(Math.addExact(boughtPaise,soldPaise));
        long ex=round(turnover.multiply(EXCHANGE)),se=round(turnover.multiply(SEBI));
        return brokerage+ex+se+round(BigDecimal.valueOf(brokerage+ex+se).multiply(GST))
            +round(BigDecimal.valueOf(soldPaise).multiply(STT_SELL))+round(BigDecimal.valueOf(boughtPaise).multiply(STAMP_BUY));
    }
    private static long round(BigDecimal paise){return paise.setScale(0,RoundingMode.HALF_UP).longValueExact();}
}
