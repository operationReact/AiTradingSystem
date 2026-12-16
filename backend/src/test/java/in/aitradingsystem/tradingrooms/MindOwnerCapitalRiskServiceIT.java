package in.aitradingsystem.tradingrooms;

import in.aitradingsystem.risk.RiskPolicyConfigRepository;
import in.aitradingsystem.support.AbstractPostgresIT;
import in.aitradingsystem.user.UserAccountStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

class MindOwnerCapitalRiskServiceIT extends AbstractPostgresIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired UserAccountStore users;
    @Autowired CustomerPaperWalletService wallets;
    @Autowired RiskPolicyConfigRepository policies;
    @Autowired MindOwnerCapitalRiskService service;
    private UUID owner(){
        String key=UUID.randomUUID().toString();
        var u=users.createUser("owner-risk-"+key,"Risk test","risk-"+key+"@example.test","test:customer");
        jdbc.update("UPDATE app_user SET role='CUSTOMER' WHERE id=?",u.id());
        return u.id();
    }
    private UUID room(UUID owner){
        UUID room=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO customer_trading_room(id,user_id,name,focus,planned_budget_inr,risk_preference,mode,status,market_scope)
            VALUES(?,?,?,'INTRADAY',10000,'BALANCED','PAPER','DRAFT','EQUITY')
            """,room,owner,"Owner Risk IT "+room);
        wallets.activate(owner,room);
        return room;
    }
    @Test void approvalIsExactOwnerAndVersionBoundAndRevocable(){
        UUID owner=owner(),other=owner();
        room(owner);room(owner);room(other);
        var p=policies.requireActive();
        var before=service.inspect(owner);
        assertEquals(2,before.wallets());
        assertTrue(before.blockers().contains("OWNER_POLICY_APPROVAL_REQUIRED"));
        assertThrows(IllegalArgumentException.class,()->service.approve(owner,
                new MindOwnerCapitalRiskService.ApprovalRequest(p.id(),p.version(),1000000,
                        new BigDecimal("30"),"NO")));
        assertThrows(IllegalArgumentException.class,()->service.approve(owner,
                new MindOwnerCapitalRiskService.ApprovalRequest(p.id(),p.version()+1,1000000,
                        new BigDecimal("30"),"APPROVE EXACT PAPER CAPITAL POLICY")));
        var approved=service.approve(owner,new MindOwnerCapitalRiskService.ApprovalRequest(
                p.id(),p.version(),1000000,new BigDecimal("30"),"APPROVE EXACT PAPER CAPITAL POLICY"));
        assertEquals(p.id(),approved.policyId());
        var after=service.inspect(owner);
        assertEquals(approved,after.approval());
        assertFalse(after.blockers().contains("OWNER_POLICY_APPROVAL_REQUIRED"));
        assertTrue(service.inspect(other).blockers().contains("OWNER_POLICY_APPROVAL_REQUIRED"));
        assertFalse(after.orderDispatchAuthorized());
        service.revoke(owner);
        assertTrue(service.inspect(owner).blockers().contains("OWNER_POLICY_APPROVAL_REQUIRED"));
    }
    @Test void accountAndSectorLimitsRejectMissingAndExcessiveEvidence(){
        UUID policy=UUID.randomUUID();
        var a=new MindOwnerCapitalRiskService.Approval(policy,1,1000000,
                new BigDecimal("30"),Instant.now());
        var r=new MindOwnerCapitalRiskService.Report(Instant.now(),policy,1,a,2,3,0,0,
                new BigDecimal("8000"),Map.of("BANK",new BigDecimal("2500")),"BANK",List.of());
        assertTrue(MindOwnerCapitalRiskService.withinLimits(r,50000));
        assertFalse(MindOwnerCapitalRiskService.withinLimits(r,50001));
        var other=new MindOwnerCapitalRiskService.Report(r.asOf(),policy,1,a,2,3,0,0,
                r.markedGrossInr(),r.sectorExposureInr(),"IT",List.of());
        assertTrue(MindOwnerCapitalRiskService.withinLimits(other,200000));
        assertFalse(MindOwnerCapitalRiskService.withinLimits(other,200001));
        var blocked=new MindOwnerCapitalRiskService.Report(r.asOf(),policy,1,a,2,3,1,0,
                r.markedGrossInr(),r.sectorExposureInr(),"IT",List.of("DERIVATIVE_RISK_NOT_VERIFIED"));
        assertFalse(MindOwnerCapitalRiskService.withinLimits(blocked,1));
    }
}
