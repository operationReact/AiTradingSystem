package in.aitradingsystem.provider;

import in.aitradingsystem.config.AngelOneProperties;
import in.aitradingsystem.provider.angelone.*;
import in.aitradingsystem.provider.upstox.*;
import in.aitradingsystem.user.CustomerIdentityStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Backend-only restoration of the explicitly configured ACTIVE Cognito owner.
 * No app session, order coordinator, broker dispatch, or credentials from Flutter.
 * An explicit broker disconnect is durable; sign-out only revokes app access.
 */
@Service
public final class OwnerBrokerAutoConnectionService {
    private static final Logger LOG = LoggerFactory.getLogger(OwnerBrokerAutoConnectionService.class);
    private static final Duration RETRY_DELAY = Duration.ofMinutes(15);
    private final CustomerIdentityStore identities;
    private final JdbcClient jdbc;
    private final CustomerAngelOneSessionService angel;
    private final OwnerAngelOneSsmService ssm;
    private final OwnerAngelOneLambdaService lambda;
    private final CustomerAngelOneLiveQuoteService liveQuotes;
    private final AngelOneProperties angelProps;
    private final CustomerUpstoxOAuthService upstox;
    private final OwnerUpstoxTotpService totp;
    private final Clock clock;
    private final String subject, issuer;
    private final boolean enabled;
    private final Object angelLock = new Object(), upstoxLock = new Object();
    private volatile Instant angelRetryAt = Instant.EPOCH, upstoxRetryAt = Instant.EPOCH;

    public OwnerBrokerAutoConnectionService(CustomerIdentityStore identities, JdbcClient jdbc,
            CustomerAngelOneSessionService angel, OwnerAngelOneSsmService ssm,
            OwnerAngelOneLambdaService lambda, CustomerAngelOneLiveQuoteService liveQuotes,
            AngelOneProperties angelProps, CustomerUpstoxOAuthService upstox,
            OwnerUpstoxTotpService totp, Clock clock,
            @Value("${MINTTICK_ANGEL_ONE_OWNER_SUB:}") String subject,
            @Value("${MINTTICK_COGNITO_ISSUER:}") String issuer,
            @Value("${MINTTICK_OWNER_BROKER_AUTO_RESTORE_ENABLED:false}") boolean enabled) {
        this.identities = identities; this.jdbc = jdbc; this.angel = angel; this.ssm = ssm;
        this.lambda = lambda; this.liveQuotes = liveQuotes; this.angelProps = angelProps;
        this.upstox = upstox; this.totp = totp; this.clock = clock;
        this.subject = subject; this.issuer = issuer; this.enabled = enabled;
    }

    private Optional<UUID> owner() {
        if (!enabled || subject == null || subject.isBlank() || issuer == null || issuer.isBlank()) return Optional.empty();
        return identities.find("cognito", issuer, subject)
            .filter(a -> "ACTIVE".equals(a.status()) && "CUSTOMER".equals(a.role()))
            .map(CustomerIdentityStore.CustomerAccount::id);
    }

    public boolean manages(UUID id) {
        return id != null && owner().filter(id::equals).isPresent();
    }

    private void requireOwner(UUID id) {
        if (!manages(id)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Owner broker automation unavailable");
    }

    private boolean paused(UUID id, String broker) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM owner_broker_auto_restore_pause WHERE user_id=:id AND broker=:broker)")
            .param("id", id).param("broker", broker).query(Boolean.class).single();
    }

    private void pause(UUID id, String broker) {
        jdbc.sql("INSERT INTO owner_broker_auto_restore_pause(user_id, broker) VALUES (:id,:broker) ON CONFLICT DO NOTHING")
            .param("id", id).param("broker", broker).update();
    }

    private void resume(UUID id, String broker) {
        jdbc.sql("DELETE FROM owner_broker_auto_restore_pause WHERE user_id=:id AND broker=:broker")
            .param("id", id).param("broker", broker).update();
    }

    private void checkAllowed(UUID id, String broker, boolean explicit) {
        requireOwner(id);
        if (!explicit && paused(id, broker))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Automatic broker restoration paused by owner");
    }

    private void checkCooldown(boolean explicit, Instant retryAt) {
        if (!explicit && clock.instant().isBefore(retryAt))
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Broker restoration cooldown");
    }

    public CustomerAngelOneSessionService.ConnectionStatus angelStatus(UUID id) {
        requireOwner(id);
        var status = angel.status(id);
        return status.connected() ? status : lambda.status(id);
    }

    public CustomerAngelOneSessionService.ConnectionStatus connectAngel(UUID id, boolean explicit) {
        synchronized (angelLock) {
            checkAllowed(id, "ANGEL_ONE", explicit);
            var status = angelStatus(id);
            if (!status.connected()) {
                checkCooldown(explicit, angelRetryAt);
                angelRetryAt = clock.instant().plus(RETRY_DELAY);
                if (angelProps.credentialsConfigured()) {
                    status = angel.connect(id, angelProps.apiKey(), angelProps.clientCode(),
                        angelProps.password(), AngelOneTotp.generate(angelProps.totpSecret(), clock.instant()));
                } else if (ssm.available()) {
                    status = ssm.connect(id);
                } else if (lambda.available()) {
                    status = lambda.connect(id);
                }
            }
            if (status.connected()) {
                if (explicit) resume(id, "ANGEL_ONE");
            }
            return status;
        }
    }

    public CustomerUpstoxOAuthService.Status connectUpstox(UUID id, boolean explicit) {
        synchronized (upstoxLock) {
            checkAllowed(id, "UPSTOX", explicit);
            var status = upstox.status(id);
            if (!status.connected() && totp.available()) {
                checkCooldown(explicit, upstoxRetryAt);
                upstoxRetryAt = clock.instant().plus(RETRY_DELAY);
                status = totp.connect(id);
            }
            if (status.connected()) {
                if (explicit) resume(id, "UPSTOX");
            }
            return status;
        }
    }

    public void pauseAngel(UUID id) {
        synchronized (angelLock) {
            requireOwner(id);
            pause(id, "ANGEL_ONE");
            liveQuotes.disconnect(id);
            lambda.disconnect(id);
            angel.disconnect(id);
        }
    }

    public void pauseUpstox(UUID id) {
        synchronized (upstoxLock) {
            requireOwner(id);
            pause(id, "UPSTOX");
            upstox.disconnect(id);
        }
    }

    @Scheduled(initialDelay = 15000, fixedDelay = 60000)
    public void restore() {
        try {
            owner().ifPresent(id -> {
                try {
                    if (!paused(id, "ANGEL_ONE") && !clock.instant().isBefore(angelRetryAt)
                            && !angelStatus(id).connected()) {
                        var status = connectAngel(id, false);
                        LOG.info("Owner Angel One auto restore connected={}", status.connected());
                    }
                } catch (RuntimeException e) {
                    LOG.warn("Owner Angel One auto restore unavailable");
                }
                try {
                    if (totp.available() && !paused(id, "UPSTOX") && !clock.instant().isBefore(upstoxRetryAt)
                            && !upstox.status(id).connected()) {
                        var status = connectUpstox(id, false);
                        LOG.info("Owner Upstox auto restore connected={}", status.connected());
                    }
                } catch (RuntimeException e) {
                    LOG.warn("Owner Upstox auto restore unavailable");
                }
            });
        } catch (RuntimeException e) {
            LOG.warn("Owner broker restore identity or pause state unavailable");
        }
    }
}
