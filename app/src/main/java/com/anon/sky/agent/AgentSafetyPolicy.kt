package com.anon.sky.agent

/**
 * Local policy is authoritative. Model-generated risk labels are advisory only.
 * No action is executed by the reasoning layer.
 */
object AgentSafetyPolicy {
    private const val MAX_STEPS = 6
    private const val MAX_TEXT_LENGTH = 240

    fun validate(plan: AgentPlan): AgentPlan {
        val safeSteps = plan.steps
            .take(MAX_STEPS)
            .filter { it.action != AgentAction.NONE }
            .map { step ->
                val locallyAssignedRisk = when (step.action) {
                    AgentAction.TYPE_TEXT -> AgentRisk.HIGH
                    AgentAction.TAP, AgentAction.OPEN_APP -> AgentRisk.MEDIUM
                    AgentAction.INSPECT_SCREEN, AgentAction.SCROLL, AgentAction.WAIT -> AgentRisk.LOW
                    AgentAction.NONE -> AgentRisk.LOW
                }
                step.copy(
                    description = step.description.take(MAX_TEXT_LENGTH),
                    target = step.target.take(100),
                    value = step.value.take(MAX_TEXT_LENGTH),
                    risk = maxRisk(step.risk, locallyAssignedRisk),
                    // All proposed device actions require a separate confirmation stage.
                    requiresConfirmation = true
                )
            }

        return plan.copy(
            reply = plan.reply.take(1200),
            language = plan.language.take(35),
            intent = plan.intent.take(100),
            steps = safeSteps
        )
    }

    private fun maxRisk(first: AgentRisk, second: AgentRisk): AgentRisk =
        if (first.ordinal >= second.ordinal) first else second
}
