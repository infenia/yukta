// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.supervisor;

import com.infenia.yukta.service.review.TestSupervisor;
import java.util.List;
import lombok.experimental.UtilityClass;

/** Builds the supervisor lookup the Spring context would provide. */
@UtilityClass
public class SupervisorTestSupport {

  /**
   * Lookup that finds exactly the given supervisors.
   *
   * @param supervisors the supervisors
   * @return the lookup
   */
  public static List<TestSupervisor> providerOf(final TestSupervisor... supervisors) {
    return List.of(supervisors);
  }
}
