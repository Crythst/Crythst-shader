package io.mikaple.crythst.shader.mixin.client;

import com.mojang.renderpearl.backend.vulkan.Destroyable;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanTransientMemory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(VulkanCommandEncoder.class)
public interface VulkanCommandEncoderAccessor {
    @Invoker("allocateDescriptorSet")
    long crythst$allocateDescriptorSet(long descriptorSetLayout);

    @Invoker("queueForDestroy")
    void crythst$queueForDestroy(Destroyable destroyable);

    @Accessor("transientMemory")
    VulkanTransientMemory crythst$transientMemory();
}
