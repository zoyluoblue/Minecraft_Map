package com.zoyluo.minecraftmap.session;

/**
 * Client-thread gate for one active profile. A journaled-but-uncommitted config transaction is a
 * durable lock: starting another config transaction or changing the selected profile could leave
 * two profile journals competing for the shared global/server authorities.
 */
final class ProfileMutationGate {
    private boolean configOutcomePending;
    private boolean durableConfigTransactionPending;
    private boolean profileActionPending;

    ProfileMutationGate(boolean durableConfigTransactionPending) {
        this.durableConfigTransactionPending = durableConfigTransactionPending;
    }

    boolean tryBeginConfig(boolean writerIdle) {
        if (!writerIdle
                || configOutcomePending
                || durableConfigTransactionPending
                || profileActionPending) {
            return false;
        }
        configOutcomePending = true;
        return true;
    }

    void completeConfig(CoalescingProfileWriter.ConfigPersistence persistence) {
        configOutcomePending = false;
        if (persistence == CoalescingProfileWriter.ConfigPersistence.JOURNALED_PENDING) {
            durableConfigTransactionPending = true;
        } else if (persistence == CoalescingProfileWriter.ConfigPersistence.COMMITTED) {
            durableConfigTransactionPending = false;
        }
    }

    boolean tryBeginProfileAction(boolean drainIdle, boolean configWriterIdle, boolean catalogWriterIdle) {
        if (!drainIdle
                || !configWriterIdle
                || !catalogWriterIdle
                || configOutcomePending
                || durableConfigTransactionPending
                || profileActionPending) {
            return false;
        }
        profileActionPending = true;
        return true;
    }

    void completeProfileAction() {
        profileActionPending = false;
    }

    boolean durableConfigTransactionPending() {
        return durableConfigTransactionPending;
    }

    boolean profileActionPending() {
        return profileActionPending;
    }
}
