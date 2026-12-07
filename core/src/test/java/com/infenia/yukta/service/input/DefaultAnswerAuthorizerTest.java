// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.input;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.infenia.yukta.model.input.InputRoute;
import com.infenia.yukta.model.input.Tier;
import com.infenia.yukta.plugin.control.Principal;
import com.infenia.yukta.plugin.control.SupervisorCapabilities;
import com.infenia.yukta.plugin.control.SupervisorScope;
import com.infenia.yukta.plugin.control.VotingMode;
import com.infenia.yukta.plugin.input.Audience;
import com.infenia.yukta.plugin.input.InputForbiddenException;
import com.infenia.yukta.plugin.input.InputKind;
import com.infenia.yukta.plugin.input.InputRequest;
import com.infenia.yukta.plugin.input.InputRequestSpec;
import com.infenia.yukta.plugin.input.InputRisk;
import com.infenia.yukta.plugin.input.TimeoutAction;
import com.infenia.yukta.security.ApiRole;
import com.infenia.yukta.service.input.route.RouteResolver;
import com.infenia.yukta.service.runtime.ExecutionControl;
import com.infenia.yukta.service.runtime.store.ExecutionControlStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.test.StepVerifier;

/** The authorisation matrix: who may answer which request, and the rule that fails otherwise. */
@NoArgsConstructor
@SuppressWarnings({"PMD.TooManyMethods", "PMD.AvoidDuplicateLiterals", "PMD.ExcessiveImports"})
class DefaultAnswerAuthorizerTest {

  private static final String OP = "op";

  private final ExecutionControlStore runs = mock(ExecutionControlStore.class);

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  private final DefaultAnswerAuthorizer authorizer = new DefaultAnswerAuthorizer(runs, meters);

  private static ActorInfo human(final ApiRole role, final String... sessions) {
    return ActorInfo.human(OP, role, Set.of(sessions));
  }

  private static ActorInfo agent(final ApiRole role, final String... sessions) {
    return ActorInfo.agent("claude", role, Set.of(sessions));
  }

  private static ActorInfo supervisor(
      final boolean canAnswer, final InputRisk max, final SupervisorScope scope) {
    return ActorInfo.supervisor(
        "sup",
        new SupervisorCapabilities(SupervisorCapabilities.ALL_COMMANDS, canAnswer, max),
        scope);
  }

  private static InputRequest request(final InputRisk risk) {
    return request(risk, Audience.CURRENT_TIER);
  }

  private static InputRequest request(final InputRisk risk, final Audience audience) {
    return InputTestSupport.request(
        "r1",
        InputTestSupport.spec("k", InputKind.APPROVAL, risk, audience, List.of(), null, Map.of()));
  }

  /** Each case: the actor, the risk, and the rule that fails (null when the actor may answer). */
  /* default */ static Stream<Arguments> matrix() {
    final SupervisorScope global = new SupervisorScope.Session("session");
    return Stream.of(
        Arguments.of("operator on LOW", human(ApiRole.OPERATOR), InputRisk.LOW, null),
        Arguments.of("operator on MEDIUM", human(ApiRole.OPERATOR), InputRisk.MEDIUM, null),
        Arguments.of("operator on HIGH", human(ApiRole.OPERATOR), InputRisk.HIGH, null),
        Arguments.of("admin on HIGH", human(ApiRole.ADMIN), InputRisk.HIGH, null),
        Arguments.of("agent key on MEDIUM", agent(ApiRole.OPERATOR), InputRisk.MEDIUM, null),
        Arguments.of("agent key never answers HIGH", agent(ApiRole.ADMIN), InputRisk.HIGH, "risk"),
        Arguments.of(
            "agent key of another session", agent(ApiRole.OPERATOR, "x"), InputRisk.LOW, "scope"),
        Arguments.of("agent viewer is no target", agent(ApiRole.VIEWER), InputRisk.LOW, "audience"),
        Arguments.of("viewer is no target", human(ApiRole.VIEWER), InputRisk.LOW, "audience"),
        Arguments.of(
            "key of the right session", human(ApiRole.OPERATOR, "session"), InputRisk.LOW, null),
        Arguments.of(
            "key of another session", human(ApiRole.OPERATOR, "other"), InputRisk.LOW, "scope"),
        Arguments.of(
            "supervisor may answer LOW",
            supervisor(true, InputRisk.MEDIUM, global),
            InputRisk.LOW,
            null),
        Arguments.of(
            "supervisor may answer MEDIUM up to MEDIUM",
            supervisor(true, InputRisk.MEDIUM, global),
            InputRisk.MEDIUM,
            null),
        Arguments.of(
            "supervisor never answers HIGH",
            supervisor(true, InputRisk.HIGH, global),
            InputRisk.HIGH,
            "risk"),
        Arguments.of(
            "supervisor above its maxRisk",
            supervisor(true, InputRisk.LOW, global),
            InputRisk.MEDIUM,
            "risk"),
        Arguments.of(
            "supervisor without canAnswer",
            supervisor(false, InputRisk.HIGH, global),
            InputRisk.LOW,
            "risk"),
        Arguments.of(
            "supervisor of another session",
            supervisor(true, InputRisk.MEDIUM, new SupervisorScope.Session("other")),
            InputRisk.LOW,
            "scope"),
        Arguments.of(
            "supervisor of the session",
            supervisor(true, InputRisk.MEDIUM, new SupervisorScope.Session("session")),
            InputRisk.LOW,
            null),
        Arguments.of(
            "supervisor of the asking node's section",
            supervisor(
                true, InputRisk.MEDIUM, SupervisorScope.parse("workflow:session/workflow//node")),
            InputRisk.LOW,
            null),
        Arguments.of(
            "supervisor of another section",
            supervisor(
                true,
                InputRisk.MEDIUM,
                SupervisorScope.parse("workflow:session/workflow//other.*")),
            InputRisk.LOW,
            "scope"),
        Arguments.of("unauthenticated", ActorInfo.unauthenticated(), InputRisk.LOW, "audience"),
        Arguments.of(
            "external is no default target", ActorInfo.external("t"), InputRisk.LOW, "audience"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("matrix")
  void answerIsAllowedOrNamesTheFailedRule(
      final String name, final ActorInfo actor, final InputRisk risk, final String failedRule) {
    final var result = authorizer.authorize(new AnswerContext(request(risk), actor, false));

    if (failedRule == null) {
      StepVerifier.create(result).verifyComplete();
    } else {
      StepVerifier.create(result)
          .expectErrorSatisfies(error ->
              assertThat(error)
                  .isInstanceOf(InputForbiddenException.class)
                  .hasMessageContaining("Rule '" + failedRule + "'")
                  .extracting(e -> ((InputForbiddenException) e).rule())
                  .isEqualTo(failedRule))
          .verify();
      assertThat(meters.counter("yukta.input.denied", "rule", failedRule).count()).isEqualTo(1.0);
    }
  }

  @Test
  void namedAudienceMustContainTheActor() {
    final InputRequest request =
        request(InputRisk.LOW, new Audience(List.of("key:alice", "supervisor:sup")));

    StepVerifier.create(
            authorizer.authorize(
                new AnswerContext(
                    request, ActorInfo.human("alice", ApiRole.OPERATOR, Set.of()), false)))
        .verifyComplete();
    StepVerifier.create(
            authorizer.authorize(
                new AnswerContext(
                    request, ActorInfo.human("bob", ApiRole.OPERATOR, Set.of()), false)))
        .expectErrorMessage("Rule 'audience': human 'bob' is not in the audience of the request")
        .verify();
    StepVerifier.create(
            authorizer.authorize(
                new AnswerContext(
                    request,
                    supervisor(true, InputRisk.MEDIUM, new SupervisorScope.Session("session")),
                    false)))
        .verifyComplete();
  }

  @Test
  void anAudienceSelectorCanNameOneSupervisorOrAnAdmin() {
    final InputRequest forOther = request(InputRisk.LOW, new Audience(List.of("supervisor:other")));
    final InputRequest forAdmin = request(InputRisk.LOW, new Audience(List.of("role:ADMIN")));

    StepVerifier.create(
            authorizer.authorize(
                new AnswerContext(
                    forOther,
                    supervisor(true, InputRisk.MEDIUM, new SupervisorScope.Session("session")),
                    false)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("audience"))
        .verify();
    StepVerifier.create(
            authorizer.authorize(new AnswerContext(forAdmin, human(ApiRole.OPERATOR), false)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("audience"))
        .verify();
    StepVerifier.create(
            authorizer.authorize(new AnswerContext(forAdmin, human(ApiRole.ADMIN), false)))
        .verifyComplete();
  }

  @Test
  void anExternalCallerMatchesItsOwnTierSelector() {
    final InputRequest request = request(InputRisk.LOW, new Audience(List.of("external:ops")));
    final InputRequest tiered =
        new InputRequest(
            request.id(),
            request.key(),
            request.sessionId(),
            request.workflowId(),
            request.executionId(),
            request.nodeId(),
            request.spec(),
            request.state(),
            request.version(),
            "ops",
            List.of("external:ops"),
            null,
            request.deadline(),
            request.createdAt(),
            request.updatedAt());

    StepVerifier.create(
            authorizer.authorize(new AnswerContext(tiered, ActorInfo.external("ops"), false)))
        .verifyComplete();
    StepVerifier.create(
            authorizer.authorize(new AnswerContext(tiered, ActorInfo.external("other"), false)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("audience"))
        .verify();
  }

  @Test
  void tokenActorStandsForTheTierItsRequestWasDeliveredTo() {
    final InputRequest base = request(InputRisk.HIGH);
    final InputRequest delivered =
        new InputRequest(
            base.id(),
            base.key(),
            base.sessionId(),
            base.workflowId(),
            base.executionId(),
            base.nodeId(),
            base.spec(),
            base.state(),
            base.version(),
            "hook",
            List.of("external:webhook:ops"),
            null,
            base.deadline(),
            base.createdAt(),
            base.updatedAt());

    // the token endpoint only lets an external actor in for a HIGH request when the tier is HUMAN
    StepVerifier.create(
            authorizer.authorize(new AnswerContext(delivered, ActorInfo.external("hook"), false)))
        .verifyComplete();
    StepVerifier.create(
            authorizer.authorize(new AnswerContext(delivered, ActorInfo.external("other"), false)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("audience"))
        .verify();

    // a tier of operators only is not an external responder, whatever the token says
    final InputRequest operators =
        new InputRequest(
            base.id(),
            base.key(),
            base.sessionId(),
            base.workflowId(),
            base.executionId(),
            base.nodeId(),
            base.spec(),
            base.state(),
            base.version(),
            "hook",
            List.of("role:OPERATOR"),
            null,
            base.deadline(),
            base.createdAt(),
            base.updatedAt());
    StepVerifier.create(
            authorizer.authorize(new AnswerContext(operators, ActorInfo.external("hook"), false)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("audience"))
        .verify();
  }

  @Test
  void requestsOwnTierTargetsDecideTheTierRule() {
    // an audience that admits operators, on a tier whose targets are admins only
    final InputRequest open = request(InputRisk.LOW, new Audience(List.of("role:OPERATOR")));
    final InputRequest adminsOnly =
        new InputRequest(
            open.id(),
            open.key(),
            open.sessionId(),
            open.workflowId(),
            open.executionId(),
            open.nodeId(),
            open.spec(),
            open.state(),
            open.version(),
            "second",
            List.of("role:ADMIN"),
            null,
            open.deadline(),
            open.createdAt(),
            open.updatedAt());

    StepVerifier.create(
            authorizer.authorize(new AnswerContext(adminsOnly, human(ApiRole.OPERATOR), false)))
        .expectErrorSatisfies(error -> {
          assertThat(((InputForbiddenException) error).rule()).isEqualTo("tier");
          assertThat(error).hasMessageContaining("tier 'second'");
        })
        .verify();
    StepVerifier.create(
            authorizer.authorize(new AnswerContext(adminsOnly, human(ApiRole.ADMIN), false)))
        .verifyComplete();
  }

  @Test
  void escalatingNeedsNoRightToAnswerButStillTheAudienceTierAndScope() {
    final ActorInfo cannotAnswer =
        supervisor(false, InputRisk.LOW, new SupervisorScope.Session("session"));
    final ActorInfo wrongScope =
        supervisor(true, InputRisk.HIGH, new SupervisorScope.Session("other"));

    StepVerifier.create(
            authorizer.authorize(new AnswerContext(request(InputRisk.HIGH), cannotAnswer, true)))
        .verifyComplete();
    StepVerifier.create(
            authorizer.authorize(
                new AnswerContext(request(InputRisk.HIGH), human(ApiRole.OPERATOR), true)))
        .verifyComplete();
    StepVerifier.create(
            authorizer.authorize(new AnswerContext(request(InputRisk.LOW), wrongScope, true)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("scope"))
        .verify();
    StepVerifier.create(
            authorizer.authorize(
                new AnswerContext(request(InputRisk.LOW), ActorInfo.unauthenticated(), true)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("audience"))
        .verify();
  }

  @Test
  void supervisorCannotAnswerForRunItStarted() {
    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.payload()).thenReturn(Map.of(DefaultAnswerAuthorizer.STARTER_KEY, "sup"));
    when(runs.findByExecutionId("exec")).thenReturn(Optional.of(control));
    final ActorInfo starter =
        supervisor(true, InputRisk.MEDIUM, new SupervisorScope.Session("session"));

    StepVerifier.create(
            authorizer.authorize(new AnswerContext(request(InputRisk.LOW), starter, false)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("separation"))
        .verify();
  }

  @Test
  void runStartedByAnotherSupervisorOrNoneDoesNotBlockTheAnswer() {
    final ExecutionControl control = mock(ExecutionControl.class);
    when(control.payload()).thenReturn(Map.of(DefaultAnswerAuthorizer.STARTER_KEY, "someone-else"));
    when(runs.findByExecutionId("exec")).thenReturn(Optional.of(control));
    final ActorInfo answerer =
        supervisor(true, InputRisk.MEDIUM, new SupervisorScope.Session("session"));

    StepVerifier.create(
            authorizer.authorize(new AnswerContext(request(InputRisk.LOW), answerer, false)))
        .verifyComplete();
  }

  @Test
  void supervisorWithoutCapabilitiesCannotAnswer() {
    final ActorInfo bare =
        new ActorInfo(
            ActorInfo.Type.SUPERVISOR,
            "sup",
            null,
            null,
            null,
            new SupervisorScope.Session("session"));

    StepVerifier.create(
            authorizer.authorize(new AnswerContext(request(InputRisk.LOW), bare, false)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("risk"))
        .verify();
  }

  @Test
  void supervisorWithoutScopeWatchesNothing() {
    final ActorInfo unscoped =
        new ActorInfo(
            ActorInfo.Type.SUPERVISOR,
            "sup",
            null,
            null,
            new SupervisorCapabilities(SupervisorCapabilities.ALL_COMMANDS, true, InputRisk.MEDIUM),
            null);

    StepVerifier.create(
            authorizer.authorize(new AnswerContext(request(InputRisk.LOW), unscoped, false)))
        .expectErrorSatisfies(
            error -> assertThat(((InputForbiddenException) error).rule()).isEqualTo("scope"))
        .verify();
  }

  private DefaultAnswerAuthorizer withRoute(final Principal.Kind type) {
    final Tier tier =
        new Tier("hook", List.of("external:webhook:ops"), null, VotingMode.FIRST, 0, 0, type, null);
    final Tier first =
        new Tier(
            "first",
            List.of("supervisor:*"),
            null,
            VotingMode.FIRST,
            0,
            0,
            Principal.Kind.SUPERVISOR,
            null);
    final RouteResolver routes =
        new RouteResolver(
            Map.of("r", new InputRoute("r", List.of(first, tier), TimeoutAction.FAIL)), null);
    return new DefaultAnswerAuthorizer(runs, meters, CommandProposals.NONE, routes);
  }

  private static InputRequest inTier(final InputRisk risk, final String tier, final String route) {
    return inTier(risk, tier, route, "external:webhook:ops");
  }

  private static InputRequest inTier(
      final InputRisk risk, final String tier, final String route, final String target) {
    final InputRequest base =
        InputTestSupport.request(
            "r1",
            new InputRequestSpec(
                "k",
                InputKind.APPROVAL,
                "Deploy?",
                Map.of(),
                List.of(),
                null,
                risk,
                Audience.CURRENT_TIER,
                java.time.Duration.ofMinutes(10),
                TimeoutAction.FAIL,
                null,
                route,
                "TEST"));
    return new InputRequest(
        base.id(),
        base.key(),
        base.sessionId(),
        base.workflowId(),
        base.executionId(),
        base.nodeId(),
        base.spec(),
        base.state(),
        base.version(),
        tier,
        List.of(target),
        null,
        base.deadline(),
        base.createdAt(),
        base.updatedAt());
  }

  @Test
  void externalActorAnswersHighOnlyInTierMadeForPeople() {
    final ActorInfo token = ActorInfo.external("hook");

    StepVerifier.create(
            withRoute(Principal.Kind.HUMAN)
                .authorize(new AnswerContext(inTier(InputRisk.HIGH, "hook", "r"), token, false)))
        .verifyComplete();
    StepVerifier.create(
            withRoute(Principal.Kind.SUPERVISOR)
                .authorize(new AnswerContext(inTier(InputRisk.HIGH, "hook", "r"), token, false)))
        .expectErrorSatisfies(error ->
            assertThat(error)
                .isInstanceOf(InputForbiddenException.class)
                .hasMessageContaining("tier made for people"))
        .verify();
  }

  @Test
  void personIsNotAskedForTierType() {
    StepVerifier.create(
            withRoute(Principal.Kind.SUPERVISOR)
                .authorize(
                    new AnswerContext(
                        inTier(InputRisk.HIGH, "hook", "r", "role:OPERATOR"),
                        ActorInfo.human(OP, ApiRole.OPERATOR, Set.of()),
                        false)))
        .verifyComplete();
  }

  @Test
  void tierTypeMattersOnlyForAnExternalActorOnHighAndNotWhenHandingUp() {
    final DefaultAnswerAuthorizer autoTier = withRoute(Principal.Kind.SUPERVISOR);
    final ActorInfo token = ActorInfo.external("hook");

    StepVerifier.create(
            autoTier.authorize(new AnswerContext(inTier(InputRisk.LOW, "hook", "r"), token, false)))
        .verifyComplete();
    StepVerifier.create(
            autoTier.authorize(new AnswerContext(inTier(InputRisk.HIGH, "hook", "r"), token, true)))
        .verifyComplete();
  }
}
