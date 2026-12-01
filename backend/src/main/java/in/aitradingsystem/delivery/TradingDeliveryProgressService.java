package in.aitradingsystem.delivery;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Delivery evidence is deliberately separate from trading/strategy eligibility. */
@Service
public class TradingDeliveryProgressService {
    private static final Set<String> STATES = Set.of("IN_PROGRESS","BLOCKED","REVIEW","VERIFIED","REOPENED");
    private static final Set<String> KINDS = Set.of("CI","DATA","RUNTIME","REVIEW");
    public static final String IMPLEMENTATION_COMPLETED = "IMPLEMENTATION_COMPLETED";
    private final JdbcClient jdbc;
    private final Clock clock;

    public TradingDeliveryProgressService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record Receipt(long sequence, UUID receiptKey, String ticketId, int definitionVersion,
        String state, String receiptKind, String evidenceRef, String revision, String reasonCode, Instant observedAt) {}
    public record Request(UUID receiptKey, long expectedSequence, int definitionVersion,
        String state, String receiptKind, String evidenceRef, String revision, String reasonCode) {}
    public record Ticket(String id, String program, String phase, String title, String acceptance,
        String notionUrl, int definitionVersion, List<String> dependsOn, String status,
        String blocker, Receipt receipt, List<StageEvidence> stageEvidence, Receipt completionReceipt) {
        public Ticket(String id, String program, String phase, String title, String acceptance,
            String notionUrl, int definitionVersion, List<String> dependsOn, String status,
            String blocker, Receipt receipt, List<StageEvidence> stageEvidence) {
            this(id,program,phase,title,acceptance,notionUrl,definitionVersion,dependsOn,status,
                blocker,receipt,stageEvidence,null);
        }
        @JsonProperty("implementationCompleted")
        public boolean implementationCompleted() {
            return completionReceipt!=null || (receipt!=null && receipt.definitionVersion()==definitionVersion
                && "VERIFIED".equals(receipt.state()));
        }
        public Ticket(String id, String program, String phase, String title, String acceptance,
            String notionUrl, int definitionVersion, List<String> dependsOn, String status,
            String blocker, Receipt receipt) {
            this(id,program,phase,title,acceptance,notionUrl,definitionVersion,dependsOn,status,
                blocker,receipt,List.of());
        }
    }
    /** Latest receipt of each kind for the current definition. Historical evidence is not acceptance. */
    public record StageEvidence(String kind,String state,String evidenceRef,String revision,
        String reasonCode,Instant observedAt) {}
    public record Phase(String program, String phase, int total, long verified, long blocked, long completed) {
        public Phase(String program,String phase,int total,long verified,long blocked) {
            this(program,phase,total,verified,blocked,verified);
        }
    }
    public record Program(String program, int total, long verified, long blocked, long inProgress,
        List<Phase> phases, long completed) {
        public Program(String program,int total,long verified,long blocked,long inProgress,List<Phase> phases) {
            this(program,total,verified,blocked,inProgress,phases,verified);
        }
    }
    public record Observation(String program, String ticketId, String metric, Long count,
        String source, String state, Instant observedAt) {}
    public record Snapshot(String contractVersion, Instant generatedAt, List<Program> programs,
        List<Ticket> tickets, List<Observation> observations, boolean tradingAuthority) {}

    private record Definition(String id, String program, String phase, String title,
        String acceptance, String notionUrl, int version) {}

    private static final String RECEIPT_COLUMNS = "sequence_id,receipt_key,ticket_id,definition_version,state,receipt_kind,evidence_ref,revision,reason_code,observed_at";
    private static Receipt receipt(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Receipt(rs.getLong("sequence_id"),rs.getObject("receipt_key",UUID.class),
            rs.getString("ticket_id"),rs.getInt("definition_version"),rs.getString("state"),
            rs.getString("receipt_kind"),rs.getString("evidence_ref"),rs.getString("revision"),
            rs.getString("reason_code"),rs.getTimestamp("observed_at").toInstant());
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Snapshot snapshot() {
        return readSnapshot();
    }

    /** Read the scheduled worker's durable, owner-scoped observations. */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Snapshot ownerSnapshot(String subject, UUID owner) {
        if(subject==null || subject.isBlank() || owner==null) throw new IllegalArgumentException("Owner required");
        var snapshot=readSnapshot();
        Instant now=clock.instant();
        var observations=jdbc.sql("""
            SELECT t.program,o.ticket_id,o.metric,o.metric_count,o.source,o.state,o.observed_at
              FROM trading_delivery_observation o JOIN trading_delivery_ticket t USING(ticket_id)
             WHERE o.owner_subject=:subject AND o.owner_id=:owner ORDER BY t.program,o.ticket_id,o.metric
            """).param("subject",subject).param("owner",owner).query((rs,n)->{
                Instant at=rs.getTimestamp("observed_at").toInstant();
                String source=rs.getString("source");
                boolean stale=at.isAfter(now.plusSeconds(120)) || at.isBefore(now.minusSeconds(
                    "GITHUB_PROVIDER".equals(source)?900:("FNO_PREPARATION_CHECKPOINT".equals(source)?600:300)));
                return new Observation(rs.getString("program"),rs.getString("ticket_id"),rs.getString("metric"),
                    stale?null:rs.getObject("metric_count",Long.class),source,
                    stale?"STALE":rs.getString("state"),at);
            }).list();
        return new Snapshot(snapshot.contractVersion(),snapshot.generatedAt(),snapshot.programs(),
            snapshot.tickets(),observations,false);
    }

    private Snapshot readSnapshot() {
        var definitions = jdbc.sql("""
            SELECT ticket_id,program,phase,title,acceptance,notion_url,definition_version
              FROM trading_delivery_ticket ORDER BY program,ticket_id
            """).query((rs,n)->new Definition(rs.getString(1),rs.getString(2),rs.getString(3),
                rs.getString(4),rs.getString(5),rs.getString(6),rs.getInt(7))).list();
        Map<String,Definition> byId = new LinkedHashMap<>();
        for (var d:definitions) byId.put(d.id(),d);
        Map<String,List<String>> deps = new HashMap<>();
        jdbc.sql("SELECT ticket_id,depends_on FROM trading_delivery_dependency ORDER BY ticket_id,depends_on")
            .query((rs,n)->Map.entry(rs.getString(1),rs.getString(2))).list()
            .forEach(e->deps.computeIfAbsent(e.getKey(),k->new ArrayList<>()).add(e.getValue()));
        Map<String,Receipt> latest = new HashMap<>();
        jdbc.sql("SELECT DISTINCT ON (ticket_id) "+RECEIPT_COLUMNS+
            " FROM trading_delivery_event ORDER BY ticket_id,sequence_id DESC")
            .query(TradingDeliveryProgressService::receipt).list().forEach(e->latest.put(e.ticketId(),e));
        Map<String,List<StageEvidence>> evidence=new HashMap<>();
        jdbc.sql("""
            SELECT DISTINCT ON (e.ticket_id,e.receipt_kind) e.ticket_id,e.receipt_kind,e.state,
                e.evidence_ref,e.revision,e.reason_code,e.observed_at
              FROM trading_delivery_event e JOIN trading_delivery_ticket t USING(ticket_id)
             WHERE e.definition_version=t.definition_version
             ORDER BY e.ticket_id,e.receipt_kind,e.sequence_id DESC
            """).query((rs,n)->Map.entry(rs.getString("ticket_id"),new StageEvidence(
                rs.getString("receipt_kind"),rs.getString("state"),rs.getString("evidence_ref"),
                rs.getString("revision"),rs.getString("reason_code"),rs.getTimestamp("observed_at").toInstant())))
            .list().forEach(e->evidence.computeIfAbsent(e.getKey(),k->new ArrayList<>()).add(e.getValue()));
        // Explicit engineering completion is an append-only attestation, not REVIEW.
        // It survives later same-revision review, but not reopening, a blocker, or a new revision.
        Map<String,Receipt> completion=new HashMap<>();
        jdbc.sql("""
            SELECT DISTINCT ON (e.ticket_id) e.*
              FROM trading_delivery_event e JOIN trading_delivery_ticket t USING(ticket_id)
             WHERE e.definition_version=t.definition_version AND e.state='IN_PROGRESS'
               AND e.reason_code='IMPLEMENTATION_COMPLETED' AND e.receipt_kind IN ('CI','DATA','RUNTIME')
               AND NOT EXISTS (SELECT 1 FROM trading_delivery_event n
                   WHERE n.ticket_id=e.ticket_id AND n.sequence_id>e.sequence_id
                     AND (n.state IN ('BLOCKED','REOPENED') OR n.revision<>e.revision
                          OR n.definition_version<>e.definition_version))
             ORDER BY e.ticket_id,e.sequence_id DESC
            """).query(TradingDeliveryProgressService::receipt).list().forEach(e->completion.put(e.ticketId(),e));
        Map<String,Ticket> resolved=new HashMap<>();
        List<Ticket> tickets=new ArrayList<>();
        for (var d:definitions) tickets.add(resolve(d.id(),byId,deps,latest,evidence,completion,resolved,new HashSet<>()));
        List<Program> programs=new ArrayList<>();
        for (String program:List.of("INTRADAY","SWING","FNO","LONG_TERM","SHARED")) {
            var selected=tickets.stream().filter(t->t.program().equals(program)).toList();
            Map<String,List<Ticket>> grouped=new LinkedHashMap<>();
            selected.forEach(t->grouped.computeIfAbsent(t.phase(),k->new ArrayList<>()).add(t));
            List<Phase> phases=grouped.entrySet().stream().map(e->new Phase(program,e.getKey(),
                e.getValue().size(),count(e.getValue(),"VERIFIED"),count(e.getValue(),"BLOCKED"),
                e.getValue().stream().filter(Ticket::implementationCompleted).count())).toList();
            programs.add(new Program(program,selected.size(),count(selected,"VERIFIED"),
                count(selected,"BLOCKED"),count(selected,"IN_PROGRESS")+count(selected,"REVIEW"),phases,
                selected.stream().filter(Ticket::implementationCompleted).count()));
        }
        return new Snapshot("trading.delivery.v1",clock.instant(),List.copyOf(programs),List.copyOf(tickets),List.of(),false);
    }

    private static long count(List<Ticket> rows,String state) {
        return rows.stream().filter(t->state.equals(t.status())).count();
    }

    private static Ticket resolve(String id,Map<String,Definition> definitions,Map<String,List<String>> deps,
        Map<String,Receipt> latest,Map<String,List<StageEvidence>> evidence,
        Map<String,Receipt> completion,Map<String,Ticket> memo,Set<String> visiting) {
        if (memo.containsKey(id)) return memo.get(id);
        Definition d=definitions.get(id);
        if (d==null || !visiting.add(id)) throw new IllegalStateException("Invalid delivery dependency registry");
        List<String> dependencies=List.copyOf(deps.getOrDefault(id,List.of()));
        Receipt e=latest.get(id);
        String state=e==null || "REOPENED".equals(e.state()) ? "BACKLOG" : e.state();
        String blocker="BLOCKED".equals(state)?e.reasonCode():null;
        if(e!=null && e.definitionVersion()!=d.version()) {
            state="BLOCKED"; blocker="DEFINITION_CHANGED";
        }
        for(String dependency:dependencies) {
            Ticket required=resolve(dependency,definitions,deps,latest,evidence,completion,memo,visiting);
            // A newer acceptance/reopening of a prerequisite invalidates old dependent approval.
            if("VERIFIED".equals(state) && (!"VERIFIED".equals(required.status()) ||
                    required.receipt()==null || required.receipt().sequence()>e.sequence())) {
                state="BLOCKED"; blocker="DEPENDENCY_REVIEW_REQUIRED:"+dependency;
            }
        }
        visiting.remove(id);
        Ticket result=new Ticket(id,d.program(),d.phase(),d.title(),d.acceptance(),d.notionUrl(),
            d.version(),dependencies,state,blocker,e,List.copyOf(evidence.getOrDefault(id,List.of())),completion.get(id));
        memo.put(id,result);
        return result;
    }

    /** Authenticated operator/worker supplies an evidence reference; only a reviewed receipt
     * can accept a ticket. This is an attestation, not independent validation of the URL contents.
     * A read or write here can never authorize trading. */
    @Transactional
    public Receipt record(String ticketId, Request input) {
        validate(input);
        jdbc.sql("SELECT id FROM trading_delivery_write_lock WHERE id=1 FOR UPDATE").query(Integer.class).single();
        var prior=jdbc.sql("SELECT "+RECEIPT_COLUMNS+" FROM trading_delivery_event WHERE receipt_key=:key")
            .param("key",input.receiptKey()).query(TradingDeliveryProgressService::receipt).optional();
        if(prior.isPresent()) {
            Receipt e=prior.get();
            if(!e.ticketId().equals(ticketId)||e.definitionVersion()!=input.definitionVersion()||
                !e.state().equals(input.state())||!e.receiptKind().equals(input.receiptKind())||
                !e.evidenceRef().equals(input.evidenceRef())||!e.revision().equals(input.revision())||
                !e.reasonCode().equals(input.reasonCode())) throw conflict("Receipt key already used");
            return e;
        }
        var snap=readSnapshot();
        Ticket ticket=snap.tickets().stream().filter(t->t.id().equals(ticketId)).findFirst()
            .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Unknown delivery ticket"));
        long sequence=ticket.receipt()==null?0:ticket.receipt().sequence();
        if(sequence!=input.expectedSequence()||ticket.definitionVersion()!=input.definitionVersion())
            throw conflict("Ticket changed; refresh before recording evidence");
        if(IMPLEMENTATION_COMPLETED.equals(input.reasonCode()) && ticket.receipt()!=null &&
                Set.of("REVIEW","VERIFIED").contains(ticket.receipt().state()))
            throw conflict("Completion cannot overwrite review or acceptance");
        if("VERIFIED".equals(input.state())) {
            Map<String,Ticket> index=new HashMap<>();
            snap.tickets().forEach(t->index.put(t.id(),t));
            if(ticket.dependsOn().stream().anyMatch(id->!"VERIFIED".equals(index.get(id).status())))
                throw conflict("Prerequisite acceptance required");
            if(ticket.receipt()==null || !"REVIEW".equals(ticket.receipt().state()) ||
                    ticket.receipt().definitionVersion()!=input.definitionVersion() ||
                    !ticket.receipt().revision().equals(input.revision()))
                throw conflict("Review evidence must precede acceptance");
            if(ticket.dependsOn().stream().anyMatch(id ->
                    index.get(id).receipt().sequence()>ticket.receipt().sequence()))
                throw conflict("Prerequisite acceptance changed after review; fresh review required");
        }
        return jdbc.sql("""
            INSERT INTO trading_delivery_event(receipt_key,ticket_id,definition_version,state,receipt_kind,
                evidence_ref,revision,reason_code)
            VALUES(:key,:ticket,:version,:state,:kind,:ref,:revision,:reason)
            RETURNING
            """+RECEIPT_COLUMNS)
            .param("key",input.receiptKey()).param("ticket",ticketId).param("version",input.definitionVersion())
            .param("state",input.state()).param("kind",input.receiptKind()).param("ref",input.evidenceRef())
            .param("revision",input.revision()).param("reason",input.reasonCode())
            .query(TradingDeliveryProgressService::receipt).single();
    }

    static void validate(Request r) {
        if(r==null||r.receiptKey()==null||r.expectedSequence()<0||r.definitionVersion()<1||
            r.state()==null||!STATES.contains(r.state())||r.receiptKind()==null||!KINDS.contains(r.receiptKind())||
            r.revision()==null||!r.revision().matches("[0-9a-f]{40}")||
            r.reasonCode()==null||!r.reasonCode().matches("[A-Z0-9_]{1,80}")||
            r.evidenceRef()==null||!r.evidenceRef().matches(
                "(https://github\\.com/operationReact/AiTradingSystem/(pull/[0-9]{1,12}|actions/runs/[0-9]{1,16}|commit/[a-f0-9]{40})|(RUN|SSM):[a-f0-9-]{36}|DATASET:[a-f0-9]{64})")||
            ("VERIFIED".equals(r.state())&&!"REVIEW".equals(r.receiptKind())) ||
            (IMPLEMENTATION_COMPLETED.equals(r.reasonCode()) &&
                (!"IN_PROGRESS".equals(r.state()) || "REVIEW".equals(r.receiptKind())))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid delivery evidence");
        }
    }
    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT,message);
    }
}
