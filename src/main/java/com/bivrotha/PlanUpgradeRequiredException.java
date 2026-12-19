package com.bivrotha;

import java.util.Map;

/** 402 plan_upgrade_required: the feature needs {@link #requiredPlan()}. */
public class PlanUpgradeRequiredException extends BivrothaException {
    private final String requiredPlan;
    private final String feature;

    PlanUpgradeRequiredException(int status, String body, Map<?, ?> j) {
        super(status, body, j, null);
        this.requiredPlan = str(j.get("requiredPlan"));
        this.feature = str(j.get("feature"));
    }

    public String requiredPlan() { return requiredPlan; }

    public String feature() { return feature; }
}
