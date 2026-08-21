/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.exoplayer.upstream;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.Math.max;

import androidx.annotation.Nullable;
import androidx.media3.common.NuvioEngineConfig;
import androidx.media3.common.util.NullableType;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import java.util.Arrays;

/** Default implementation of {@link Allocator}. */
@UnstableApi
public final class DefaultAllocator implements Allocator {

  private static final int AVAILABLE_EXTRA_CAPACITY = 100;

  private final boolean trimOnReset;
  private final int individualAllocationSize;
  private final boolean forceNativeAllocation;
  @Nullable private final byte[] initialAllocationBlock;
  // Native (off-heap) allocations created up front; null when the initial allocations are heap
  // slices of initialAllocationBlock, or after reset() released them (see trimOnReset).
  private @NullableType Allocation[] initialAllocations;

  private int targetBufferSize;
  private int allocatedCount;
  private int availableCount;
  private @NullableType Allocation[] availableAllocations;
  // True between reset() (with trimOnReset) and the next setTargetBufferSize(>0). Releases that
  // arrive in this window come from loaders out-living the player; they are trimmed immediately
  // so native memory is returned instead of being parked in a pool nobody will trim again.
  private boolean trimLateReleases;

  /**
   * Constructs an instance without creating any {@link Allocation}s up front.
   *
   * @param trimOnReset Whether memory is freed when the allocator is reset. Should be true unless
   *     the allocator will be re-used by multiple player instances. If set to false, trimming can
   *     be forced by calling {@link #setTargetBufferSize(int)} manually when required.
   * @param individualAllocationSize The length of each individual {@link Allocation}.
   */
  public DefaultAllocator(boolean trimOnReset, int individualAllocationSize) {
    this(trimOnReset, individualAllocationSize, 0, false);
  }

  /**
   * Constructs an instance with some {@link Allocation}s created up front.
   *
   * <p>Note: {@link Allocation}s created up front will never be discarded by {@link #trim()}.
   *
   * @param trimOnReset Whether memory is freed when the allocator is reset. Should be true unless
   *     the allocator will be re-used by multiple player instances. If set to false, trimming can
   *     be forced by calling {@link #setTargetBufferSize(int)} manually when required.
   * @param individualAllocationSize The length of each individual {@link Allocation}.
   * @param initialAllocationCount The number of allocations to create up front.
   */
  public DefaultAllocator(
      boolean trimOnReset, int individualAllocationSize, int initialAllocationCount) {
    this(trimOnReset, individualAllocationSize, initialAllocationCount, false);
  }

  /**
   * Constructs an instance forcing native allocation or fallback to global configuration.
   *
   * <p>Note: native {@link Allocation}s created up front are never discarded by {@link #trim()}, but
   * they are released by {@link #reset()} when {@code trimOnReset} is set: the native memory is owned
   * by this instance and nothing frees it when a per-player allocator is dropped.
   *
   * @param trimOnReset Whether memory is freed when the allocator is reset.
   * @param individualAllocationSize The length of each individual {@link Allocation}.
   * @param initialAllocationCount The number of allocations to create up front.
   * @param forceNativeAllocation Whether to force native off-heap memory allocation regardless of
   *     settings.
   */
  public DefaultAllocator(
      boolean trimOnReset,
      int individualAllocationSize,
      int initialAllocationCount,
      boolean forceNativeAllocation) {
    checkArgument(individualAllocationSize > 0);
    checkArgument(initialAllocationCount >= 0);
    this.trimOnReset = trimOnReset;
    this.individualAllocationSize = individualAllocationSize;
    this.forceNativeAllocation = forceNativeAllocation;
    this.availableCount = initialAllocationCount;
    this.availableAllocations = new Allocation[initialAllocationCount + AVAILABLE_EXTRA_CAPACITY];
    boolean useNativeAllocation =
        forceNativeAllocation || NuvioEngineConfig.get().isNativeAllocationEnabled();
    if (initialAllocationCount > 0 && !useNativeAllocation) {
      initialAllocationBlock = new byte[initialAllocationCount * individualAllocationSize];
      initialAllocations = null;
      for (int i = 0; i < initialAllocationCount; i++) {
        int allocationOffset = i * individualAllocationSize;
        availableAllocations[i] = new Allocation(initialAllocationBlock, allocationOffset);
      }
    } else if (initialAllocationCount > 0) {
      initialAllocationBlock = null;
      initialAllocations = new Allocation[initialAllocationCount];
      for (int i = 0; i < initialAllocationCount; i++) {
        Allocation allocation = createAllocation(individualAllocationSize);
        availableAllocations[i] = allocation;
        initialAllocations[i] = allocation;
      }
    } else {
      initialAllocationBlock = null;
      initialAllocations = null;
    }
  }

  public synchronized void reset() {
    if (trimOnReset) {
      // Native preallocations are released like any other pooled allocation from here on.
      initialAllocations = null;
      trimLateReleases = true;
      targetBufferSize = 0;
      trim();
    }
  }

  public synchronized void setTargetBufferSize(int targetBufferSize) {
    boolean targetBufferSizeReduced = targetBufferSize < this.targetBufferSize;
    this.targetBufferSize = targetBufferSize;
    if (targetBufferSize > 0) {
      // A new playback target ends the post-reset window; pooling resumes.
      trimLateReleases = false;
    }
    if (targetBufferSizeReduced) {
      trim();
    }
  }

  @Override
  public synchronized Allocation allocate() {
    allocatedCount++;
    Allocation allocation;
    if (availableCount > 0) {
      allocation = checkNotNull(availableAllocations[--availableCount]);
      availableAllocations[availableCount] = null;
    } else {
      allocation = createAllocation(individualAllocationSize);
      if (allocatedCount > availableAllocations.length) {
        // Make availableAllocations be large enough to contain all allocations made by this
        // allocator so that release() does not need to grow the availableAllocations array. See
        // [Internal ref: b/209801945].
        availableAllocations = Arrays.copyOf(availableAllocations, availableAllocations.length * 2);
      }
    }
    return allocation;
  }

  @Override
  public synchronized void release(Allocation allocation) {
    availableAllocations[availableCount++] = allocation;
    allocatedCount--;
    if (trimLateReleases) {
      trim();
    }
  }

  @Override
  public synchronized void release(@Nullable AllocationNode allocationNode) {
    while (allocationNode != null) {
      availableAllocations[availableCount++] = allocationNode.getAllocation();
      allocatedCount--;
      allocationNode = allocationNode.next();
    }
    if (trimLateReleases) {
      trim();
    }
  }

  @Override
  public synchronized void trim() {
    int targetAllocationCount = Util.ceilDivide(targetBufferSize, individualAllocationSize);
    int targetAvailableCount = max(0, targetAllocationCount - allocatedCount);
    if (targetAvailableCount >= availableCount) {
      // We're already at or below the target.
      return;
    }

    if (initialAllocationBlock != null || initialAllocations != null) {
      // Some allocations were created up front. Re-order the available allocations so that they
      // come first and are retained when trimming.
      int lowIndex = 0;
      int highIndex = availableCount - 1;
      while (lowIndex <= highIndex) {
        Allocation lowAllocation = checkNotNull(availableAllocations[lowIndex]);
        if (isInitialAllocation(lowAllocation)) {
          lowIndex++;
        } else {
          Allocation highAllocation = checkNotNull(availableAllocations[highIndex]);
          if (!isInitialAllocation(highAllocation)) {
            highIndex--;
          } else {
            availableAllocations[lowIndex++] = highAllocation;
            availableAllocations[highIndex--] = lowAllocation;
          }
        }
      }
      // lowIndex is the index of the first allocation not backed by an initial block.
      targetAvailableCount = max(targetAvailableCount, lowIndex);
      if (targetAvailableCount >= availableCount) {
        // We're already at or below the target.
        return;
      }
    }

    // Discard allocations beyond the target.
    for (int i = targetAvailableCount; i < availableCount; i++) {
      Allocation allocation = availableAllocations[i];
      if (allocation != null && allocation.buffer != null) {
        freeAllocation(allocation);
      }
    }
    Arrays.fill(availableAllocations, targetAvailableCount, availableCount, null);
    availableCount = targetAvailableCount;
  }

  @Override
  public synchronized int getTotalBytesAllocated() {
    return allocatedCount * individualAllocationSize;
  }

  /** Returns the total number of bytes currently occupied by unused (pooled) allocations. */
  public synchronized int getAvailableBytes() {
    return availableCount * individualAllocationSize;
  }

  /** Returns the total number of bytes held by this allocator: allocated plus pooled. */
  public synchronized int getMemoryFootprint() {
    return (allocatedCount + availableCount) * individualAllocationSize;
  }

  @Override
  public int getIndividualAllocationLength() {
    return individualAllocationSize;
  }

  /** Returns the total number of bytes currently occupied by unused allocations. */
  public synchronized int getUnusedBytesAllocated() {
    return availableCount * individualAllocationSize;
  }

  private Allocation createAllocation(int size) {
    if (!forceNativeAllocation && !NuvioEngineConfig.get().isNativeAllocationEnabled()) {
      return new Allocation(new byte[size], 0);
    }
    @Nullable Allocation allocation = DefaultAllocatorNative.createAllocation(size);
    return allocation != null
        ? allocation
        : new Allocation(java.nio.ByteBuffer.allocateDirect(size), 0);
  }

  private boolean isInitialAllocation(Allocation allocation) {
    if (initialAllocationBlock != null && allocation.data == initialAllocationBlock) {
      return true;
    }
    if (initialAllocations != null) {
      for (Allocation initialAllocation : initialAllocations) {
        if (allocation == initialAllocation) {
          return true;
        }
      }
    }
    return false;
  }

  private static void freeAllocation(Allocation allocation) {
    if (allocation.nativeHandle != 0) {
      DefaultAllocatorNative.freeAllocation(allocation);
    }
  }
}
