package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.UserAccountStore;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.junit.jupiter.api.Assertions.*;

class MindPaperCashReservationServiceIT extends AbstractPostgresIT {
    @Autowired JdbcClient jdbc;
    @Autowired UserAccountStore users;
    @Autowired CustomerPaperWalletService wallets;
    @Autowired MindPaperCashReservationService reservations;
    @Autowired CustomerPaperSharedWalletAuditService audit;
    private UUID owner(){
        String s=UUID.randomUUID().toString();
        var u=users.createUser("reserve-"+s,"Reservation test","reserve-"+s+"@example.test","test:customer");
        jdbc.sql("UPDATE app_user SET role='CUSTOMER' WHERE id=:id").param("id",u.id()).update();
        return u.id();
    }
    private UUID room(UUID owner){
        UUID room=UUID.randomUUID();
        jdbc.sql("""
            INSERT INTO customer_trading_room(id,user_id,name,focus,planned_budget_inr,risk_preference,mode,status,market_scope)
            VALUES(:id,:owner,:name,'INTRADAY',5000,'BALANCED','PAPER','DRAFT','EQUITY')
            """).param("id",room).param("owner",owner).param("name","Reserve "+room).update();
        wallets.activate(owner,room);wallets.setPaused(owner,room,false);
        return room;
    }
    @Test void reserveReleaseAndAuditConserveCash(){
        UUID owner=owner(),room=room(owner),key=UUID.randomUUID();
        long version=wallets.get(owner,room).ledgerVersion();
        Instant expiry=Instant.now().plusSeconds(90).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var first=reservations.reserve(owner,room,key,123,200000,version,expiry);
        assertEquals(first,reservations.reserve(owner,room,key,123,200000,version,expiry));
        assertEquals(300000,wallets.get(owner,room).availableCashPaise());
        assertEquals(200000,wallets.get(owner,room).reservedCashPaise());
        assertTrue(audit.inspect(owner,room).cashAndRealizedPnlReconciled());
        assertThrows(IllegalStateException.class,()->reservations.reserve(owner,room,key,123,100,version,expiry));
        assertThrows(IllegalStateException.class,()->reservations.release(owner(),room,key));
        assertFalse(first.orderDispatchAuthorized());
        var released=reservations.release(owner,room,key);
        assertFalse(released.active());
        assertEquals(released,reservations.release(owner,room,key));
        assertEquals(500000,wallets.get(owner,room).availableCashPaise());
        assertEquals(0,wallets.get(owner,room).reservedCashPaise());
        assertTrue(audit.inspect(owner,room).cashAndRealizedPnlReconciled());
    }
    @Test void competingRequestsWithSameWalletVersionCannotBothHold(){
        UUID owner=owner(),room=room(owner);
        long version=wallets.get(owner,room).ledgerVersion();
        Instant expiry=Instant.now().plusSeconds(90).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        try(var pool=Executors.newFixedThreadPool(2)){
            var start=new CountDownLatch(1);
            Callable<Boolean> a=()->{start.await();try{
                reservations.reserve(owner,room,UUID.randomUUID(),123,300000,version,expiry);return true;
            }catch(IllegalStateException ex){return false;}};
            Callable<Boolean> b=()->{start.await();try{
                reservations.reserve(owner,room,UUID.randomUUID(),124,300000,version,expiry);return true;
            }catch(IllegalStateException ex){return false;}};
            var x=pool.submit(a);var y=pool.submit(b);start.countDown();
            assertNotEquals(x.get(15,TimeUnit.SECONDS),y.get(15,TimeUnit.SECONDS));
        }catch(InterruptedException ex){Thread.currentThread().interrupt();throw new AssertionError(ex);}
         catch(ExecutionException|TimeoutException ex){throw new AssertionError(ex);}
        assertEquals(200000,wallets.get(owner,room).availableCashPaise());
        assertEquals(300000,wallets.get(owner,room).reservedCashPaise());
    }
    @Test void pausedWalletCannotCreateNewHold(){
        UUID owner=owner(),room=room(owner);
        wallets.setPaused(owner,room,true);
        long version=wallets.get(owner,room).ledgerVersion();
        assertThrows(IllegalStateException.class,()->reservations.reserve(owner,room,UUID.randomUUID(),
                123,100,version,Instant.now().plusSeconds(60)));
    }
}
