package in.aitradingsystem.tradingrooms;
import in.aitradingsystem.provider.upstox.UpstoxFnoInstrumentUniverse;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MindOptionMultiUnderlyingTest {
    private static final String NIFTY=FnoLongOptionCrossoverV1.UNDERLYING;
    private static final String BANK="NSE_INDEX|Nifty Bank";
    private static final String STOCK="NSE_EQ|INE002A01018";
    private static final LocalDate TODAY=LocalDate.of(2026,12,18);

    private static UpstoxFnoInstrumentUniverse.Contract contract(String key,String underlying,String symbol,String type,LocalDate expiry,int strike,int lot){
        return new UpstoxFnoInstrumentUniverse.Contract(key,underlying,symbol,symbol+expiry+strike+type,type,expiry,
            BigDecimal.valueOf(strike),lot,new BigDecimal("5"),BigDecimal.valueOf(1800),false);
    }

    @Test void underlyingsExpiriesAndLotSizesComeFromTheListedMaster(){
        LocalDate e1=LocalDate.of(2026,12,23),e2=LocalDate.of(2026,12,30),old=LocalDate.of(2026,12,16);
        var rows=List.of(
            contract("NSE_FO|1",BANK,"BANKNIFTY","CE",e2,52000,30),contract("NSE_FO|2",BANK,"BANKNIFTY","PE",e2,52000,30),
            contract("NSE_FO|3",NIFTY,"NIFTY","CE",e1,24000,65),contract("NSE_FO|4",NIFTY,"NIFTY","PE",e2,24000,75),
            contract("NSE_FO|5",STOCK,"RELIANCE","CE",e2,1500,500),
            contract("NSE_FO|6",BANK,"BANKNIFTY","FUT",e2,0,30),
            contract("NSE_FO|7",BANK,"BANKNIFTY","CE",old,51000,30));
        var all=MindOptionUnderlyings.summarize(rows,TODAY);
        assertEquals(List.of(BANK,STOCK,NIFTY).stream().sorted().toList(),
            all.stream().map(MindOptionUnderlyings.Underlying::underlyingKey).toList());
        var bank=all.stream().filter(u->u.underlyingKey().equals(BANK)).findFirst().orElseThrow();
        assertEquals("BANKNIFTY",bank.symbol());assertEquals("INDEX",bank.kind());assertEquals("CASH",bank.settlement());
        assertEquals(List.of(e2),bank.expiries(),"expired and futures rows are excluded");
        assertEquals(30,bank.lotSizeByExpiry().get(e2));
        var nifty=all.stream().filter(u->u.underlyingKey().equals(NIFTY)).findFirst().orElseThrow();
        assertEquals(65,nifty.lotSizeByExpiry().get(e1));assertEquals(75,nifty.lotSizeByExpiry().get(e2),"lot sizes per listed expiry, not a constant");
        var stock=all.stream().filter(u->u.underlyingKey().equals(STOCK)).findFirst().orElseThrow();
        assertEquals("STOCK",stock.kind());assertEquals("PHYSICAL",stock.settlement());
    }

    @Test void ambiguousLotOrSymbolIsFlaggedNotGuessed(){
        var e=LocalDate.of(2026,12,30);
        var rows=List.of(contract("NSE_FO|1",BANK,"BANKNIFTY","CE",e,52000,30),contract("NSE_FO|2",BANK,"BANKNIFTY","PE",e,52000,35));
        var u=MindOptionUnderlyings.summarize(rows,TODAY).getFirst();
        assertEquals("AMBIGUOUS_SYMBOL_OR_LOT",u.status());
        assertNull(u.lotSizeByExpiry().get(e));
    }

    @Test void configuredUnderlyingsAreValidatedAndBounded(){
        assertEquals(List.of(),MindOptionBasketService.parseUnderlyings(""));
        assertEquals(List.of(BANK,STOCK),MindOptionBasketService.parseUnderlyings(" "+BANK+","+NIFTY+","+STOCK+",bad|key,"+BANK));
        assertTrue(MindOptionBasketService.stockUnderlying(STOCK));
        assertFalse(MindOptionBasketService.stockUnderlying(BANK));
    }

    @Test void niftyKeysStayBareAndOtherUnderlyingsAreQualified(){
        var bar=Instant.parse("2026-12-18T05:00:00Z");
        var nifty=new MindOptionBasketService.Signal("strategy.STR-196",bar,BigDecimal.TEN);
        var bank=new MindOptionBasketService.Signal("strategy.STR-196",bar,BigDecimal.TEN,BANK);
        assertEquals("strategy.STR-196",nifty.key());
        assertEquals(BANK+"/strategy.STR-196",bank.key());
        // The same strategy open on NIFTY does not block it on BANKNIFTY.
        var next=MindOptionBasketService.nextCandidate(List.of(nifty,bank),Set.of(nifty.key()),bar);
        assertEquals(BANK,next.underlying());
        var ranked=MindOptionBasketService.rankedCandidate(List.of(nifty,bank),Set.of(),Map.of(nifty.key(),60,bank.key(),0),bar);
        assertEquals(NIFTY,ranked.underlying(),"zero score is ineligible");
    }

    @Test void regimeSignalsSkipCrossExpiryAndNakedShortsOnStocks(){
        var regime=new CustomerMindFnoResearchController.BasketRegime("RANGE",Instant.parse("2026-12-18T05:00:00Z"),BigDecimal.valueOf(52000));
        var bank=MindOptionBasketService.regimeSignals(BANK,regime,true,true).stream().map(MindOptionBasketService.Signal::strategy).toList();
        assertTrue(bank.containsAll(List.of("strategy.STR-196","strategy.STR-194","strategy.STR-195")));
        assertFalse(bank.contains("strategy.STR-199"),"no cross-expiry spreads outside NIFTY");
        var stock=MindOptionBasketService.regimeSignals(STOCK,regime,true,true).stream().map(MindOptionBasketService.Signal::strategy).toList();
        assertFalse(stock.contains("strategy.STR-194"));assertFalse(stock.contains("strategy.STR-195"));
        assertTrue(MindOptionBasketService.regimeSignals(BANK,null,true,true).isEmpty());
        assertTrue(MindOptionBasketService.regimeSignals(BANK,regime,false,true).stream().allMatch(s->BANK.equals(s.underlying())));
    }

    @Test void settlementReportParserReadsTheRequestedIndexOnly(){
        var expiry=LocalDate.of(2026,12,22);
        var csv=("DATE,INSTRUMENT,UNDERLYING,EXPIRY DATE,MTM SETTLEMENT PRICE\n"+
            "22-DEC-2026,OPTIDX,NIFTY,22-DEC-2026,24501.50\n"+
            "22-DEC-2026,OPTIDX,BANKNIFTY,22-DEC-2026,51000.25\n"+
            "22-DEC-2026,OPTSTK,RELIANCE,22-DEC-2026,1500\n").getBytes(StandardCharsets.UTF_8);
        assertEquals(new BigDecimal("51000.25"),MindOptionSettlementDownloader.parse(csv,expiry,"BANKNIFTY").orElseThrow());
        assertEquals(new BigDecimal("24501.50"),MindOptionSettlementDownloader.parse(csv,expiry).orElseThrow());
        assertTrue(MindOptionSettlementDownloader.parse(csv,expiry,"RELIANCE").isEmpty(),"stock options are physically settled");
        assertTrue(MindOptionSettlementDownloader.parse(csv,expiry,"bad symbol").isEmpty());
    }

    @Test void attestationAcceptsOtherIndicesButNeverStocks(){
        var date=LocalDate.of(2026,12,22);var after=Instant.parse("2026-12-22T10:10:00Z");
        var bank=new MindOptionSettlementController.Input(date,new BigDecimal("51000.25"),"FOSett_prce_22122026.csv","a".repeat(64),BANK,"BANKNIFTY");
        assertTrue(MindOptionSettlementController.valid(bank,after));
        var stock=new MindOptionSettlementController.Input(date,new BigDecimal("1500"),"FOSett_prce_22122026.csv","a".repeat(64),STOCK,"RELIANCE");
        assertFalse(MindOptionSettlementController.valid(stock,after));
        var half=new MindOptionSettlementController.Input(date,new BigDecimal("51000.25"),"FOSett_prce_22122026.csv","a".repeat(64),BANK,null);
        assertFalse(MindOptionSettlementController.valid(half,after));
        assertTrue(MindOptionSettlementController.valid(new MindOptionSettlementController.Input(date,new BigDecimal("24500"),"FOSett_prce_22122026.csv","a".repeat(64)),after));
    }

    @Test void physicalBasketsDefaultToCashOnlyForLegacyNiftyRows(){
        var legacy=new MindOptionBasketService.Basket(UUID.randomUUID(),"strategy.STR-181",TODAY,1,0,null,null,null,null);
        assertFalse(legacy.physical());assertEquals(NIFTY,legacy.underlying());
        var stock=new MindOptionBasketService.Basket(UUID.randomUUID(),"strategy.STR-181",TODAY,1,0,null,null,null,null,STOCK,"PHYSICAL");
        assertTrue(stock.physical());
    }
}
