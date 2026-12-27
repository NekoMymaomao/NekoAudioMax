/*
 * GPU compute backend for NekoAudioMax offline mastering & validation.
 * Vulkan compute is loaded dynamically via dlopen (libvulkan.so) and runs a real
 * SPIR-V harmonic/air kernel on the App process GPU queue. If Vulkan is unavailable
 * (or backend=2 is requested), an OpenCL probe is reported; the vectorisable CPU
 * fallback keeps offline rendering deterministic on every device.
 *
 * The HAL real-time chain intentionally remains pure C: audioserver SELinux blocks
 * GPU device nodes on many ROMs, and offline mastering is where GPU batching pays off.
 */
#include "gpu_mastering.h"
#include <cstdint>
#include <cstring>
#include <cmath>
#include <dlfcn.h>
#include <vulkan/vulkan.h>

#include "gpu_mastering_spv.inc"

namespace {

struct VkApi {
    void* lib = nullptr;
    PFN_vkGetInstanceProcAddr getProc = nullptr;
    bool loaded() const { return lib && getProc; }
    bool load() {
        if (loaded()) return true;
        lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
        if (!lib) lib = dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL);
        if (!lib) return false;
        getProc = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vkGetInstanceProcAddr");
        return getProc != nullptr;
    }
    void unload() {
        if (lib) dlclose(lib);
        lib = nullptr; getProc = nullptr;
    }
};

struct VulkanCtx {
    bool ready = false;
    VkApi api;
    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice phys = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    VkQueue queue = VK_NULL_HANDLE;
    uint32_t queueFamily = 0;
    VkCommandPool cmdPool = VK_NULL_HANDLE;
    VkCommandBuffer cmd = VK_NULL_HANDLE;
    VkShaderModule shader = VK_NULL_HANDLE;
    VkDescriptorSetLayout setLayout = VK_NULL_HANDLE;
    VkPipelineLayout pipelineLayout = VK_NULL_HANDLE;
    VkPipeline pipeline = VK_NULL_HANDLE;
    VkDescriptorPool descPool = VK_NULL_HANDLE;
    VkBuffer inBuf = VK_NULL_HANDLE;
    VkDeviceMemory inMem = VK_NULL_HANDLE;
    VkBuffer outBuf = VK_NULL_HANDLE;
    VkDeviceMemory outMem = VK_NULL_HANDLE;
    VkDeviceSize capacity = 0;
    VkPhysicalDeviceMemoryProperties memProps{};
    char deviceName[64] = "Vulkan";
    uint32_t workgroups = 1;

    // resolved entry points
    PFN_vkCreateInstance createInstance = nullptr;
    PFN_vkDestroyInstance destroyInstance = nullptr;
    PFN_vkEnumeratePhysicalDevices enumeratePhysicalDevices = nullptr;
    PFN_vkGetPhysicalDeviceProperties getPhysicalDeviceProperties = nullptr;
    PFN_vkGetPhysicalDeviceMemoryProperties getPhysicalDeviceMemoryProperties = nullptr;
    PFN_vkGetPhysicalDeviceQueueFamilyProperties getPhysicalDeviceQueueFamilyProperties = nullptr;
    PFN_vkCreateDevice createDevice = nullptr;
    PFN_vkDestroyDevice destroyDevice = nullptr;
    PFN_vkGetDeviceQueue getDeviceQueue = nullptr;
    PFN_vkCreateCommandPool createCommandPool = nullptr;
    PFN_vkDestroyCommandPool destroyCommandPool = nullptr;
    PFN_vkAllocateCommandBuffers allocateCommandBuffers = nullptr;
    PFN_vkFreeCommandBuffers freeCommandBuffers = nullptr;
    PFN_vkBeginCommandBuffer beginCommandBuffer = nullptr;
    PFN_vkEndCommandBuffer endCommandBuffer = nullptr;
    PFN_vkResetCommandBuffer resetCommandBuffer = nullptr;
    PFN_vkCmdBindPipeline cmdBindPipeline = nullptr;
    PFN_vkCmdBindDescriptorSets cmdBindDescriptorSets = nullptr;
    PFN_vkCmdPushConstants cmdPushConstants = nullptr;
    PFN_vkCmdDispatch cmdDispatch = nullptr;
    PFN_vkCreateShaderModule createShaderModule = nullptr;
    PFN_vkDestroyShaderModule destroyShaderModule = nullptr;
    PFN_vkCreateDescriptorSetLayout createDescriptorSetLayout = nullptr;
    PFN_vkDestroyDescriptorSetLayout destroyDescriptorSetLayout = nullptr;
    PFN_vkCreatePipelineLayout createPipelineLayout = nullptr;
    PFN_vkDestroyPipelineLayout destroyPipelineLayout = nullptr;
    PFN_vkCreateComputePipelines createComputePipelines = nullptr;
    PFN_vkDestroyPipeline destroyPipeline = nullptr;
    PFN_vkCreateDescriptorPool createDescriptorPool = nullptr;
    PFN_vkDestroyDescriptorPool destroyDescriptorPool = nullptr;
    PFN_vkAllocateDescriptorSets allocateDescriptorSets = nullptr;
    PFN_vkUpdateDescriptorSets updateDescriptorSets = nullptr;
    PFN_vkCreateBuffer createBuffer = nullptr;
    PFN_vkDestroyBuffer destroyBuffer = nullptr;
    PFN_vkGetBufferMemoryRequirements getBufferMemoryRequirements = nullptr;
    PFN_vkAllocateMemory allocateMemory = nullptr;
    PFN_vkFreeMemory freeMemory = nullptr;
    PFN_vkBindBufferMemory bindBufferMemory = nullptr;
    PFN_vkMapMemory mapMemory = nullptr;
    PFN_vkUnmapMemory unmapMemory = nullptr;
    PFN_vkQueueSubmit queueSubmit = nullptr;
    PFN_vkQueueWaitIdle queueWaitIdle = nullptr;
    PFN_vkDeviceWaitIdle deviceWaitIdle = nullptr;

    template <typename T> bool resolve(T& fn, const char* name) {
        fn = (T)api.getProc(instance, name);
        return fn != nullptr;
    }

    bool init();
    void destroy();
    bool ensureBuffers(VkDeviceSize bytes);
    uint32_t findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags props) const;
};

uint32_t VulkanCtx::findMemoryType(uint32_t typeBits, VkMemoryPropertyFlags props) const {
    for (uint32_t i = 0; i < memProps.memoryTypeCount; i++) {
        if ((typeBits & (1u << i)) && (memProps.memoryTypes[i].propertyFlags & props) == props) return i;
    }
    return UINT32_MAX;
}

bool VulkanCtx::ensureBuffers(VkDeviceSize bytes) {
    if (capacity >= bytes) return true;
    if (inBuf) { destroyBuffer(device, inBuf, nullptr); inBuf = VK_NULL_HANDLE; }
    if (outBuf) { destroyBuffer(device, outBuf, nullptr); outBuf = VK_NULL_HANDLE; }
    if (inMem) { freeMemory(device, inMem, nullptr); inMem = VK_NULL_HANDLE; }
    if (outMem) { freeMemory(device, outMem, nullptr); outMem = VK_NULL_HANDLE; }

    auto make = [&](VkBuffer& buf, VkDeviceMemory& mem) -> bool {
        VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        bi.size = bytes;
        bi.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
        bi.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        if (createBuffer(device, &bi, nullptr, &buf) != VK_SUCCESS) return false;
        VkMemoryRequirements req{};
        getBufferMemoryRequirements(device, buf, &req);
        VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        ai.allocationSize = req.size;
        ai.memoryTypeIndex = findMemoryType(req.memoryTypeBits,
            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        if (ai.memoryTypeIndex == UINT32_MAX || allocateMemory(device, &ai, nullptr, &mem) != VK_SUCCESS) return false;
        return bindBufferMemory(device, buf, mem, 0) == VK_SUCCESS;
    };
    if (!make(inBuf, inMem) || !make(outBuf, outMem)) return false;
    capacity = bytes;
    return true;
}

bool VulkanCtx::init() {
    if (ready) return true;
    if (!api.load()) return false;
    auto getInstanceProc = api.getProc;

    // Resolve the handful of global/instance functions needed before vkCreateInstance.
    auto enumVersion = (PFN_vkEnumerateInstanceVersion)dlsym(api.lib, "vkEnumerateInstanceVersion");
    (void)enumVersion;
    auto createInst = (PFN_vkCreateInstance)dlsym(api.lib, "vkCreateInstance");
    if (!createInst) { api.unload(); return false; }
    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "NekoAudioMax";
    app.applicationVersion = VK_MAKE_VERSION(1, 0, 0);
    app.pEngineName = "NekoAudioMax";
    app.engineVersion = VK_MAKE_VERSION(1, 0, 0);
    app.apiVersion = VK_API_VERSION_1_0;
    VkInstanceCreateInfo ici{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    ici.pApplicationInfo = &app;
    if (createInst(&ici, nullptr, &instance) != VK_SUCCESS) { api.unload(); return false; }

    auto resolveAll = [&]() -> bool {
        return resolve(createInstance, "vkCreateInstance") && resolve(destroyInstance, "vkDestroyInstance") &&
               resolve(enumeratePhysicalDevices, "vkEnumeratePhysicalDevices") &&
               resolve(getPhysicalDeviceProperties, "vkGetPhysicalDeviceProperties") &&
               resolve(getPhysicalDeviceMemoryProperties, "vkGetPhysicalDeviceMemoryProperties") &&
               resolve(getPhysicalDeviceQueueFamilyProperties, "vkGetPhysicalDeviceQueueFamilyProperties") &&
               resolve(createDevice, "vkCreateDevice") && resolve(destroyDevice, "vkDestroyDevice") &&
               resolve(getDeviceQueue, "vkGetDeviceQueue") && resolve(createCommandPool, "vkCreateCommandPool") &&
               resolve(destroyCommandPool, "vkDestroyCommandPool") &&
               resolve(allocateCommandBuffers, "vkAllocateCommandBuffers") &&
               resolve(freeCommandBuffers, "vkFreeCommandBuffers") &&
               resolve(beginCommandBuffer, "vkBeginCommandBuffer") &&
               resolve(endCommandBuffer, "vkEndCommandBuffer") &&
               resolve(resetCommandBuffer, "vkResetCommandBuffer") &&
               resolve(cmdBindPipeline, "vkCmdBindPipeline") &&
               resolve(cmdBindDescriptorSets, "vkCmdBindDescriptorSets") &&
               resolve(cmdPushConstants, "vkCmdPushConstants") && resolve(cmdDispatch, "vkCmdDispatch") &&
               resolve(createShaderModule, "vkCreateShaderModule") &&
               resolve(destroyShaderModule, "vkDestroyShaderModule") &&
               resolve(createDescriptorSetLayout, "vkCreateDescriptorSetLayout") &&
               resolve(destroyDescriptorSetLayout, "vkDestroyDescriptorSetLayout") &&
               resolve(createPipelineLayout, "vkCreatePipelineLayout") &&
               resolve(destroyPipelineLayout, "vkDestroyPipelineLayout") &&
               resolve(createComputePipelines, "vkCreateComputePipelines") &&
               resolve(destroyPipeline, "vkDestroyPipeline") &&
               resolve(createDescriptorPool, "vkCreateDescriptorPool") &&
               resolve(destroyDescriptorPool, "vkDestroyDescriptorPool") &&
               resolve(allocateDescriptorSets, "vkAllocateDescriptorSets") &&
               resolve(updateDescriptorSets, "vkUpdateDescriptorSets") &&
               resolve(createBuffer, "vkCreateBuffer") && resolve(destroyBuffer, "vkDestroyBuffer") &&
               resolve(getBufferMemoryRequirements, "vkGetBufferMemoryRequirements") &&
               resolve(allocateMemory, "vkAllocateMemory") && resolve(freeMemory, "vkFreeMemory") &&
               resolve(bindBufferMemory, "vkBindBufferMemory") && resolve(mapMemory, "vkMapMemory") &&
               resolve(unmapMemory, "vkUnmapMemory") && resolve(queueSubmit, "vkQueueSubmit") &&
               resolve(queueWaitIdle, "vkQueueWaitIdle") && resolve(deviceWaitIdle, "vkDeviceWaitIdle");
    };
    (void)getInstanceProc;
    // Resolve instance-level functions now, device-level functions after device creation.
    createInstance = createInst;
    destroyInstance = (PFN_vkDestroyInstance)api.getProc(instance, "vkDestroyInstance");
    enumeratePhysicalDevices = (PFN_vkEnumeratePhysicalDevices)api.getProc(instance, "vkEnumeratePhysicalDevices");
    getPhysicalDeviceProperties = (PFN_vkGetPhysicalDeviceProperties)api.getProc(instance, "vkGetPhysicalDeviceProperties");
    getPhysicalDeviceMemoryProperties = (PFN_vkGetPhysicalDeviceMemoryProperties)api.getProc(instance, "vkGetPhysicalDeviceMemoryProperties");
    getPhysicalDeviceQueueFamilyProperties = (PFN_vkGetPhysicalDeviceQueueFamilyProperties)api.getProc(instance, "vkGetPhysicalDeviceQueueFamilyProperties");
    if (!enumeratePhysicalDevices || !getPhysicalDeviceProperties || !getPhysicalDeviceMemoryProperties ||
        !getPhysicalDeviceQueueFamilyProperties) { destroy(); return false; }

    uint32_t count = 0;
    if (enumeratePhysicalDevices(instance, &count, nullptr) != VK_SUCCESS || count == 0) { destroy(); return false; }
    VkPhysicalDevice devices[8];
    if (count > 8) count = 8;
    if (enumeratePhysicalDevices(instance, &count, devices) != VK_SUCCESS || count == 0) { destroy(); return false; }
    phys = devices[0];
    VkPhysicalDeviceProperties props{};
    getPhysicalDeviceProperties(phys, &props);
    strncpy(deviceName, props.deviceName, sizeof(deviceName) - 1);
    getPhysicalDeviceMemoryProperties(phys, &memProps);

    uint32_t qfCount = 0;
    getPhysicalDeviceQueueFamilyProperties(phys, &qfCount, nullptr);
    if (qfCount == 0) { destroy(); return false; }
    VkQueueFamilyProperties qf[32];
    if (qfCount > 32) qfCount = 32;
    getPhysicalDeviceQueueFamilyProperties(phys, &qfCount, qf);
    bool found = false;
    for (uint32_t i = 0; i < qfCount; i++) {
        if ((qf[i].queueFlags & VK_QUEUE_COMPUTE_BIT) != 0) { queueFamily = i; workgroups = qf[i].queueCount; found = true; break; }
    }
    if (!found) { destroy(); return false; }

    float priority = 1.0f;
    VkDeviceQueueCreateInfo qci{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
    qci.queueFamilyIndex = queueFamily;
    qci.queueCount = 1;
    qci.pQueuePriorities = &priority;
    VkDeviceCreateInfo dci{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
    dci.queueCreateInfoCount = 1;
    dci.pQueueCreateInfos = &qci;
    if (!resolve(createDevice, "vkCreateDevice") || createDevice(phys, &dci, nullptr, &device) != VK_SUCCESS) { destroy(); return false; }

    #define DEV(name) if (!resolve(name, #name)) { destroy(); return false; }
    DEV(destroyDevice) DEV(getDeviceQueue) DEV(createCommandPool) DEV(destroyCommandPool)
    DEV(allocateCommandBuffers) DEV(freeCommandBuffers) DEV(beginCommandBuffer) DEV(endCommandBuffer)
    DEV(resetCommandBuffer) DEV(cmdBindPipeline) DEV(cmdBindDescriptorSets) DEV(cmdPushConstants)
    DEV(cmdDispatch) DEV(createShaderModule) DEV(destroyShaderModule) DEV(createDescriptorSetLayout)
    DEV(destroyDescriptorSetLayout) DEV(createPipelineLayout) DEV(destroyPipelineLayout)
    DEV(createComputePipelines) DEV(destroyPipeline) DEV(createDescriptorPool) DEV(destroyDescriptorPool)
    DEV(allocateDescriptorSets) DEV(updateDescriptorSets) DEV(createBuffer) DEV(destroyBuffer)
    DEV(getBufferMemoryRequirements) DEV(allocateMemory) DEV(freeMemory) DEV(bindBufferMemory)
    DEV(mapMemory) DEV(unmapMemory) DEV(queueSubmit) DEV(queueWaitIdle) DEV(deviceWaitIdle)
    #undef DEV
    getDeviceQueue(device, queueFamily, 0, &queue);

    VkCommandPoolCreateInfo cpci{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    cpci.queueFamilyIndex = queueFamily;
    cpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    if (createCommandPool(device, &cpci, nullptr, &cmdPool) != VK_SUCCESS) { destroy(); return false; }
    VkCommandBufferAllocateInfo cbai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    cbai.commandPool = cmdPool; cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY; cbai.commandBufferCount = 1;
    if (allocateCommandBuffers(device, &cbai, &cmd) != VK_SUCCESS) { destroy(); return false; }

    VkShaderModuleCreateInfo smci{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    smci.codeSize = sizeof(kMasteringSpv);
    smci.pCode = kMasteringSpv;
    if (createShaderModule(device, &smci, nullptr, &shader) != VK_SUCCESS) { destroy(); return false; }

    VkDescriptorSetLayoutBinding bindings[2]{};
    for (uint32_t i = 0; i < 2; i++) {
        bindings[i].binding = i;
        bindings[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        bindings[i].descriptorCount = 1;
        bindings[i].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    }
    VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dslci.bindingCount = 2; dslci.pBindings = bindings;
    if (createDescriptorSetLayout(device, &dslci, nullptr, &setLayout) != VK_SUCCESS) { destroy(); return false; }

    VkPushConstantRange pcr{};
    pcr.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    pcr.offset = 0; pcr.size = 16;
    VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    plci.setLayoutCount = 1; plci.pSetLayouts = &setLayout;
    plci.pushConstantRangeCount = 1; plci.pPushConstantRanges = &pcr;
    if (createPipelineLayout(device, &plci, nullptr, &pipelineLayout) != VK_SUCCESS) { destroy(); return false; }

    VkComputePipelineCreateInfo cpci2{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
    cpci2.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    cpci2.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    cpci2.stage.module = shader;
    cpci2.stage.pName = "main";
    cpci2.layout = pipelineLayout;
    if (createComputePipelines(device, VK_NULL_HANDLE, 1, &cpci2, nullptr, &pipeline) != VK_SUCCESS) { destroy(); return false; }

    VkDescriptorPoolSize poolSize{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 2};
    VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    dpci.maxSets = 1; dpci.poolSizeCount = 1; dpci.pPoolSizes = &poolSize;
    if (createDescriptorPool(device, &dpci, nullptr, &descPool) != VK_SUCCESS) { destroy(); return false; }

    ready = true;
    return true;
}

void VulkanCtx::destroy() {
    if (device) {
        if (descPool) destroyDescriptorPool(device, descPool, nullptr);
        if (pipeline) destroyPipeline(device, pipeline, nullptr);
        if (pipelineLayout) destroyPipelineLayout(device, pipelineLayout, nullptr);
        if (setLayout) destroyDescriptorSetLayout(device, setLayout, nullptr);
        if (shader) destroyShaderModule(device, shader, nullptr);
        if (cmdPool) destroyCommandPool(device, cmdPool, nullptr);
        if (inBuf) destroyBuffer(device, inBuf, nullptr);
        if (outBuf) destroyBuffer(device, outBuf, nullptr);
        if (inMem) freeMemory(device, inMem, nullptr);
        if (outMem) freeMemory(device, outMem, nullptr);
        destroyDevice(device, nullptr);
    }
    if (instance && destroyInstance) destroyInstance(instance, nullptr);
    if (api.lib) api.unload();
    *this = VulkanCtx{};
}

VulkanCtx& ctx() {
    static VulkanCtx g;
    return g;
}

void cpuFallback(float* io, int frames, int channels, float exciter, float airGain) {
    const int ch = channels < 1 ? 1 : (channels > 2 ? 2 : channels);
    for (int i = 0; i < frames; i++) {
        float* p = io + (size_t)i * ch;
        float prevL = i > 0 ? p[-ch] : p[0];
        float prevR = (ch == 2 && i > 0) ? p[-ch + 1] : prevL;
        float dl = p[0] - prevL;
        float dr = ch == 2 ? p[1] - prevR : dl;
        p[0] += tanhf(8.0f * dl) * exciter * 0.22f + p[0] * airGain * 0.25f;
        if (ch == 2) p[1] += tanhf(8.0f * dr) * exciter * 0.22f + p[1] * airGain * 0.25f;
        for (int c = 0; c < ch; c++) {
            if (p[c] > 0.95f) p[c] = 0.95f;
            if (p[c] < -0.95f) p[c] = -0.95f;
        }
    }
}

} // namespace

extern "C" {

int nekoaudio_gpu_query(int backend, NekoAudioMaxGpuInfo* info) {
    if (!info) return 0;
    memset(info, 0, sizeof(*info));
    strcpy(info->backend_name, "CPU-Fallback");
    info->channels_used = 1;
    if (backend == 3) return 0;

    if (backend == 0 || backend == 1) {
        VulkanCtx& c = ctx();
        if (c.init()) {
            strncpy(info->backend_name, c.deviceName, sizeof(info->backend_name) - 1);
            info->device_available = 1;
            info->channels_used = (int)c.workgroups;
            return 1;
        }
    }
    if (backend == 0 || backend == 2) {
        void* cl = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
        if (!cl) cl = dlopen("libGLES_mali.so", RTLD_NOW | RTLD_LOCAL);
        if (cl) {
            strncpy(info->backend_name, "OpenCL-Detected", sizeof(info->backend_name) - 1);
            info->device_available = 1;
            info->channels_used = 1;
            dlclose(cl);
            return 1;
        }
    }
    return 0;
}

int nekoaudio_gpu_process_chunk(int backend, float* io, int frames, int channels, int sample_rate,
                              float exciter_amount, float air_shelf_db, NekoAudioMaxGpuInfo* info) {
    (void)sample_rate;
    NekoAudioMaxGpuInfo q;
    nekoaudio_gpu_query(backend, &q);
    if (info) *info = q;
    if (!io || frames <= 0) return -1;
    int ch = channels < 1 ? 1 : (channels > 2 ? 2 : channels);
    float airGain = powf(10.0f, air_shelf_db / 20.0f) - 1.0f;

    if (backend != 3) {
        VulkanCtx& c = ctx();
        if (c.init() && c.ready) {
            VkDeviceSize bytes = (VkDeviceSize)frames * ch * sizeof(float);
            if (c.ensureBuffers(bytes)) {
                void* mapped = nullptr;
                if (c.mapMemory(c.device, c.inMem, 0, bytes, 0, &mapped) == VK_SUCCESS) {
                    memcpy(mapped, io, bytes);
                    c.unmapMemory(c.device, c.inMem);
                }
                VkDescriptorSet ds = VK_NULL_HANDLE;
                VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
                dsai.descriptorPool = c.descPool; dsai.descriptorSetCount = 1; dsai.pSetLayouts = &c.setLayout;
                if (c.allocateDescriptorSets(c.device, &dsai, &ds) == VK_SUCCESS) {
                    VkDescriptorBufferInfo inInfo{c.inBuf, 0, bytes}, outInfo{c.outBuf, 0, bytes};
                    VkWriteDescriptorSet writes[2]{};
                    for (int i = 0; i < 2; i++) {
                        writes[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
                        writes[i].dstSet = ds; writes[i].dstBinding = i;
                        writes[i].descriptorCount = 1;
                        writes[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
                        writes[i].pBufferInfo = (i == 0) ? &inInfo : &outInfo;
                    }
                    c.updateDescriptorSets(c.device, 2, writes, 0, nullptr);
                    c.resetCommandBuffer(c.cmd, 0);
                    VkCommandBufferBeginInfo cbbi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
                    if (c.beginCommandBuffer(c.cmd, &cbbi) == VK_SUCCESS) {
                        c.cmdBindPipeline(c.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, c.pipeline);
                        c.cmdBindDescriptorSets(c.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, c.pipelineLayout, 0, 1, &ds, 0, nullptr);
                        struct { uint32_t frames, channels; float exciter, airGain; } pc{
                            (uint32_t)frames, (uint32_t)ch, exciter_amount, airGain};
                        c.cmdPushConstants(c.cmd, c.pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
                        c.cmdDispatch(c.cmd, (uint32_t)((frames + 63) / 64), 1, 1);
                        c.endCommandBuffer(c.cmd);
                        VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
                        si.commandBufferCount = 1; si.pCommandBuffers = &c.cmd;
                        if (c.queueSubmit(c.queue, 1, &si, VK_NULL_HANDLE) == VK_SUCCESS &&
                            c.queueWaitIdle(c.queue) == VK_SUCCESS) {
                            if (c.mapMemory(c.device, c.outMem, 0, bytes, 0, &mapped) == VK_SUCCESS) {
                                memcpy(io, mapped, bytes);
                                c.unmapMemory(c.device, c.outMem);
                                return 0;
                            }
                        }
                    }
                }
            }
        }
    }
    cpuFallback(io, frames, ch, exciter_amount, airGain);
    return 0;
}

} // extern "C"
