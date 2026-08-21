/*
 * Copyright (C) 2026 The Android Open Source Project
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

import static com.google.common.truth.Truth.assertThat;

import androidx.media3.common.NuvioEngineConfig;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link DefaultAllocator}. */
@RunWith(AndroidJUnit4.class)
public final class DefaultAllocatorTest {

  private static final int ALLOCATION_SIZE = 16;

  @Before
  public void setUp() {
    NuvioEngineConfig.set(NuvioEngineConfig.stockMode());
  }

  @After
  public void tearDown() {
    NuvioEngineConfig.set(NuvioEngineConfig.stockMode());
  }

  @Test
  public void release_doesNotTrimUntilExplicitlyRequested() {
    DefaultAllocator allocator = new DefaultAllocator(/* trimOnReset= */ true, ALLOCATION_SIZE);
    Allocation allocation = allocator.allocate();

    allocator.release(allocation);

    assertThat(allocator.getTotalBytesAllocated()).isEqualTo(0);
    assertThat(allocator.getAvailableBytes()).isEqualTo(ALLOCATION_SIZE);

    allocator.trim();

    assertThat(allocator.getAvailableBytes()).isEqualTo(0);
  }

  @Test
  public void releaseChain_doesNotTrimUntilExplicitlyRequested() {
    DefaultAllocator allocator = new DefaultAllocator(/* trimOnReset= */ true, ALLOCATION_SIZE);
    Allocation first = allocator.allocate();
    Allocation second = allocator.allocate();

    allocator.release(new TestAllocationNode(first, new TestAllocationNode(second, null)));

    assertThat(allocator.getTotalBytesAllocated()).isEqualTo(0);
    assertThat(allocator.getAvailableBytes()).isEqualTo(2 * ALLOCATION_SIZE);

    allocator.trim();

    assertThat(allocator.getAvailableBytes()).isEqualTo(0);
  }

  @Test
  public void setTargetBufferSize_reductionTrimsOnlyExcessAvailableAllocations() {
    DefaultAllocator allocator = new DefaultAllocator(/* trimOnReset= */ true, ALLOCATION_SIZE);
    allocator.setTargetBufferSize(3 * ALLOCATION_SIZE);
    Allocation first = allocator.allocate();
    Allocation second = allocator.allocate();
    Allocation third = allocator.allocate();
    allocator.release(first);
    allocator.release(second);
    allocator.release(third);

    allocator.setTargetBufferSize(ALLOCATION_SIZE);

    assertThat(allocator.getAvailableBytes()).isEqualTo(ALLOCATION_SIZE);
    assertThat(allocator.getMemoryFootprint()).isEqualTo(ALLOCATION_SIZE);
  }

  @Test
  public void trim_preservesInitialAllocations() {
    DefaultAllocator allocator =
        new DefaultAllocator(
            /* trimOnReset= */ true, ALLOCATION_SIZE, /* initialAllocationCount= */ 2);
    Allocation firstInitial = allocator.allocate();
    Allocation secondInitial = allocator.allocate();
    Allocation nonInitial = allocator.allocate();
    allocator.release(firstInitial);
    allocator.release(secondInitial);
    allocator.release(nonInitial);

    allocator.trim();

    assertThat(allocator.getAvailableBytes()).isEqualTo(2 * ALLOCATION_SIZE);
    assertThat(allocator.getMemoryFootprint()).isEqualTo(2 * ALLOCATION_SIZE);
  }

  @Test
  public void trim_preservesNativeInitialAllocations() {
    DefaultAllocator allocator =
        new DefaultAllocator(
            /* trimOnReset= */ true,
            ALLOCATION_SIZE,
            /* initialAllocationCount= */ 2,
            /* forceNativeAllocation= */ true);
    Allocation firstInitial = allocator.allocate();
    Allocation secondInitial = allocator.allocate();
    Allocation nonInitial = allocator.allocate();
    allocator.release(firstInitial);
    allocator.release(secondInitial);
    allocator.release(nonInitial);

    allocator.trim();

    assertThat(allocator.getAvailableBytes()).isEqualTo(2 * ALLOCATION_SIZE);
  }

  @Test
  public void reset_trimsOnlyWhenConfigured() {
    DefaultAllocator trimmingAllocator =
        new DefaultAllocator(/* trimOnReset= */ true, ALLOCATION_SIZE);
    trimmingAllocator.setTargetBufferSize(ALLOCATION_SIZE);
    Allocation trimmingAllocation = trimmingAllocator.allocate();
    trimmingAllocator.release(trimmingAllocation);

    trimmingAllocator.reset();

    assertThat(trimmingAllocator.getAvailableBytes()).isEqualTo(0);

    DefaultAllocator retainingAllocator =
        new DefaultAllocator(/* trimOnReset= */ false, ALLOCATION_SIZE);
    retainingAllocator.setTargetBufferSize(ALLOCATION_SIZE);
    Allocation retainingAllocation = retainingAllocator.allocate();
    retainingAllocator.release(retainingAllocation);

    retainingAllocator.reset();

    assertThat(retainingAllocator.getAvailableBytes()).isEqualTo(ALLOCATION_SIZE);
  }

  // Nuvio engine: allocator lifecycle. Native allocations are owned by the allocator instance —
  // nothing frees them on GC — so the per-player (trimOnReset=true) allocator must return memory
  // promptly around reset() without trimming on the hot path during playback.

  @Test
  public void release_beforeAnyTargetIsSet_doesNotTrim() {
    // Start-up: the target is still 0 while the first loads run; pooling must not thrash.
    DefaultAllocator allocator = new DefaultAllocator(/* trimOnReset= */ true, ALLOCATION_SIZE);
    Allocation allocation = allocator.allocate();

    allocator.release(allocation);

    assertThat(allocator.getAvailableBytes()).isEqualTo(ALLOCATION_SIZE);
  }

  @Test
  public void release_afterReset_trimsLateReleasesImmediately() {
    // A loader thread can release allocations after the player was stopped/released. They must
    // not be parked in the pool of an allocator that nobody will trim again.
    DefaultAllocator allocator =
        new DefaultAllocator(
            /* trimOnReset= */ true,
            ALLOCATION_SIZE,
            /* initialAllocationCount= */ 0,
            /* forceNativeAllocation= */ true);
    Allocation first = allocator.allocate();
    Allocation second = allocator.allocate();
    Allocation third = allocator.allocate();
    assertThat(allocator.getMemoryFootprint()).isEqualTo(3 * ALLOCATION_SIZE);

    allocator.reset();
    allocator.release(first);
    allocator.release(new TestAllocationNode(second, new TestAllocationNode(third, null)));

    assertThat(allocator.getMemoryFootprint()).isEqualTo(0);
    assertThat(allocator.getAvailableBytes()).isEqualTo(0);
  }

  @Test
  public void release_afterResetWithoutTrimOnReset_keepsAllocationsPooled() {
    DefaultAllocator allocator = new DefaultAllocator(/* trimOnReset= */ false, ALLOCATION_SIZE);
    Allocation allocation = allocator.allocate();

    allocator.reset();
    allocator.release(allocation);

    assertThat(allocator.getAvailableBytes()).isEqualTo(ALLOCATION_SIZE);
  }

  @Test
  public void setTargetBufferSize_afterReset_restoresPooling() {
    // stop() followed by prepare() on the same player: a new target ends the post-reset window.
    DefaultAllocator allocator = new DefaultAllocator(/* trimOnReset= */ true, ALLOCATION_SIZE);
    allocator.setTargetBufferSize(2 * ALLOCATION_SIZE);
    Allocation allocation = allocator.allocate();
    allocator.reset();
    allocator.setTargetBufferSize(2 * ALLOCATION_SIZE);

    allocator.release(allocation);

    assertThat(allocator.getAvailableBytes()).isEqualTo(ALLOCATION_SIZE);
  }

  @Test
  public void release_withTargetSet_keepsSurplusPooledUntilTrim() {
    // Hot path: release/allocate cycles during playback never free memory by themselves.
    DefaultAllocator allocator = new DefaultAllocator(/* trimOnReset= */ true, ALLOCATION_SIZE);
    allocator.setTargetBufferSize(4 * ALLOCATION_SIZE);
    Allocation[] allocations = new Allocation[4];
    for (int i = 0; i < allocations.length; i++) {
      allocations[i] = allocator.allocate();
    }
    for (Allocation allocation : allocations) {
      allocator.release(allocation);
    }
    Allocation extra = allocator.allocate();
    allocator.release(extra);

    assertThat(allocator.getMemoryFootprint()).isEqualTo(4 * ALLOCATION_SIZE);
  }

  @Test
  public void reset_withTrimOnReset_releasesNativePreallocations() {
    // Per-player allocators must not pin their native preallocations for the lifetime of the
    // object: the arena is process-wide and the allocator is simply dropped on player release.
    DefaultAllocator allocator =
        new DefaultAllocator(
            /* trimOnReset= */ true,
            ALLOCATION_SIZE,
            /* initialAllocationCount= */ 2,
            /* forceNativeAllocation= */ true);
    assertThat(allocator.getMemoryFootprint()).isEqualTo(2 * ALLOCATION_SIZE);

    allocator.reset();

    assertThat(allocator.getMemoryFootprint()).isEqualTo(0);
  }

  @Test
  public void reset_withTrimOnReset_keepsHeapPreallocationBlock() {
    // Stock behaviour: the heap initial block is one array; keeping its slices costs nothing.
    DefaultAllocator allocator =
        new DefaultAllocator(
            /* trimOnReset= */ true, ALLOCATION_SIZE, /* initialAllocationCount= */ 2);

    allocator.reset();

    assertThat(allocator.getAvailableBytes()).isEqualTo(2 * ALLOCATION_SIZE);
  }

  @Test
  public void reset_withoutTrimOnReset_keepsNativePreallocations() {
    DefaultAllocator allocator =
        new DefaultAllocator(
            /* trimOnReset= */ false,
            ALLOCATION_SIZE,
            /* initialAllocationCount= */ 2,
            /* forceNativeAllocation= */ true);

    allocator.reset();

    assertThat(allocator.getAvailableBytes()).isEqualTo(2 * ALLOCATION_SIZE);
  }

  private static final class TestAllocationNode implements Allocator.AllocationNode {

    private final Allocation allocation;
    private final Allocator.AllocationNode next;

    public TestAllocationNode(Allocation allocation, Allocator.AllocationNode next) {
      this.allocation = allocation;
      this.next = next;
    }

    @Override
    public Allocation getAllocation() {
      return allocation;
    }

    @Override
    public Allocator.AllocationNode next() {
      return next;
    }
  }
}
