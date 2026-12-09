// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.plugin.store;

import reactor.core.publisher.Mono;

/**
 * Interface for fetching encrypted or sensitive values.
 *
 * @since 0.1.0
 */
@FunctionalInterface
public interface SecretProvider {
  /**
   * Resolve a secret for a caller, so a provider can scope secrets per tenant or session.
   *
   * @param key the secret key (e.g. from decrypted:prefix)
   * @param context who asks; {@link SecretContext#NONE} when nobody in particular
   * @return a Mono containing the decrypted secret, empty if there is none
   */
  Mono<String> getSecret(String key, SecretContext context);

  /**
   * Resolve a secret with no caller: the global secret.
   *
   * @param key the secret key (e.g. from decrypted:prefix)
   * @return a Mono containing the decrypted secret, empty if there is none
   */
  default Mono<String> getSecret(final String key) {
    return getSecret(key, SecretContext.NONE);
  }
}
