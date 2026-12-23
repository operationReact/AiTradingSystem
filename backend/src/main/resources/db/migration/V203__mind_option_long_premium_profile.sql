-- Adds the bought call/put profile, and the two profiles the code already used but the check rejected.
ALTER TABLE mind_option_paper_basket DROP CONSTRAINT mind_option_exit_profile_valid;
ALTER TABLE mind_option_paper_basket ADD CONSTRAINT mind_option_exit_profile_valid CHECK (
    exit_profile IS NULL OR exit_profile IN (
        'v1:LEGACY:1500:800:1000:500',
        'v1:DIRECTIONAL:1500:800:1000:500',
        'v1:RANGE:1000:700:700:350',
        'v1:EXPANSION:2000:800:1200:600',
        'v1:CROSS_EXPIRY:1000:600:700:350',
        'v1:EQUITY_OVERLAY:1500:800:1000:500',
        'v1:EVENT_CRUSH:1000:700:700:350',
        'v1:LONG_PREMIUM:100000:2500:100000:100000'
    )
);
