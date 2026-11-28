// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited
package com.infenia.yukta.service.worker;

/**
 * How loaded one worker pool is, as an autoscaler needs it.
 *
 * @param pool the pool's name
 * @param pending node attempts that wait for a free slot of the pool
 * @param used slots in use across the pool's workers
 * @param free slots free across the pool's workers that take new attempts
 */
public record PoolLoad(String pool, int pending, int used, int free) {}
