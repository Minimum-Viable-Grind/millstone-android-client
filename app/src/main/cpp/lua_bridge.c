#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "lua.h"
#include "lauxlib.h"
#include "lualib.h"

#define HEAP_LIMIT (16u * 1024u * 1024u)
#define PROCESS_HEAP_LIMIT (64u * 1024u * 1024u)
#define MAX_WIRE (48u * 1024u)
#define HOOK_STEP 1000u
#define INSTRUCTION_LIMIT 5000000u
#define TIME_LIMIT_NS UINT64_C(2000000000)

typedef struct {
    lua_State *lua;
    pthread_t owner;
    size_t heap;
    int controller;
} Script;

typedef struct {
    Script *script;
    JNIEnv *env;
    jobject host;
    jmethodID call;
    jint operation;
    const char *argument;
    size_t argument_size;
    const char *bootstrap;
    size_t bootstrap_size;
    unsigned instructions_left;
    uint64_t deadline;
    const char *failure;
} Call;

static pthread_mutex_t heap_lock = PTHREAD_MUTEX_INITIALIZER;
static size_t total_heap;

static void *limited_alloc(void *userdata, void *memory, size_t old_size, size_t new_size) {
    Script *script = userdata;
    size_t previous = memory == NULL ? 0 : old_size;
    (void)pthread_mutex_lock(&heap_lock);
    if (new_size == 0) {
        free(memory);
        script->heap -= previous;
        total_heap -= previous;
        (void)pthread_mutex_unlock(&heap_lock);
        return NULL;
    }
    void *replacement = NULL;
    if (new_size <= HEAP_LIMIT - (script->heap - previous) &&
        new_size <= PROCESS_HEAP_LIMIT - (total_heap - previous)) {
        replacement = realloc(memory, new_size);
        if (replacement != NULL) {
            script->heap = script->heap - previous + new_size;
            total_heap = total_heap - previous + new_size;
        }
    }
    (void)pthread_mutex_unlock(&heap_lock);
    return replacement;
}

static uint64_t monotonic_ns(void) {
    struct timespec now = {0, 0};
    (void)clock_gettime(CLOCK_MONOTONIC, &now);
    return (uint64_t)now.tv_sec * UINT64_C(1000000000) + (uint64_t)now.tv_nsec;
}

static Call *active_call(lua_State *lua) {
    return *(Call **)lua_getextraspace(lua);
}

static void check_time(lua_State *lua, Call *call) {
    if (monotonic_ns() >= call->deadline) {
        call->failure = "time_limit";
        luaL_error(lua, "Lua deadline exceeded");
    }
}

static void instruction_hook(lua_State *lua, lua_Debug *debug) {
    (void)debug;
    Call *call = active_call(lua);
    if (call->instructions_left <= HOOK_STEP) {
        call->failure = "instruction_limit";
        luaL_error(lua, "Lua instruction limit exceeded");
    }
    call->instructions_left -= HOOK_STEP;
    check_time(lua, call);
}

static jbyteArray byte_array(JNIEnv *env, const void *bytes, jsize size) {
    jbyteArray result = (*env)->NewByteArray(env, size);
    if (result != NULL && size > 0) {
        (*env)->SetByteArrayRegion(env, result, 0, size, bytes);
    }
    return result;
}

static int host_call(lua_State *lua) {
    Call *call = active_call(lua);
    size_t op_size;
    size_t input_size;
    const char *op = luaL_checklstring(lua, 1, &op_size);
    const char *input = luaL_checklstring(lua, 2, &input_size);
    if (op_size > 48 || input_size > MAX_WIRE) return luaL_error(lua, "Host request is too large");
    check_time(lua, call);

    JNIEnv *env = call->env;
    if ((*env)->PushLocalFrame(env, 4) < 0) {
        (*env)->ExceptionClear(env);
        return luaL_error(lua, "Cannot create host call references");
    }
    jbyteArray operation = byte_array(env, op, (jsize)op_size);
    jbyteArray argument = NULL;
    jbyteArray result = NULL;
    if (operation != NULL && !(*env)->ExceptionCheck(env)) {
        argument = byte_array(env, input, (jsize)input_size);
    }
    if (argument != NULL && !(*env)->ExceptionCheck(env)) {
        result = (*env)->CallObjectMethod(env, call->host, call->call, operation, argument);
    }
    jbyte buffer[MAX_WIRE];
    jsize size = -1;
    if (!(*env)->ExceptionCheck(env) && result != NULL) {
        size = (*env)->GetArrayLength(env, result);
        if (size > 0 && size <= (jsize)sizeof(buffer)) {
            (*env)->GetByteArrayRegion(env, result, 0, size, buffer);
        } else {
            size = -1;
        }
    }
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        size = -1;
    }
    (*env)->PopLocalFrame(env, NULL);
    check_time(lua, call);
    if (size < 0) return luaL_error(lua, "Host call failed");
    lua_pushlstring(lua, (const char *)buffer, (size_t)size);
    return 1;
}

static void remove_global(lua_State *lua, const char *name) {
    lua_pushnil(lua);
    lua_setglobal(lua, name);
}

static void open_libraries(lua_State *lua) {
    static const luaL_Reg libraries[] = {
        {LUA_GNAME, luaopen_base}, {LUA_MATHLIBNAME, luaopen_math},
        {LUA_TABLIBNAME, luaopen_table}, {LUA_STRLIBNAME, luaopen_string},
        {LUA_UTF8LIBNAME, luaopen_utf8}, {NULL, NULL}
    };
    for (const luaL_Reg *lib = libraries; lib->name != NULL; ++lib) {
        luaL_requiref(lua, lib->name, lib->func, 1);
        lua_pop(lua, 1);
    }
    static const char *removed[] = {
        "dofile", "loadfile", "load", "collectgarbage", "pcall", "xpcall", "print", "warn", NULL
    };
    for (const char **name = removed; *name != NULL; ++name) remove_global(lua, *name);
}

static int perform(lua_State *lua) {
    Call *call = active_call(lua);
    if (call->operation == 0) {
        open_libraries(lua);
        if (luaL_loadbufferx(lua, call->bootstrap, call->bootstrap_size, "=Millstone API", "t") != LUA_OK) {
            return lua_error(lua);
        }
        lua_pushcfunction(lua, host_call);
        lua_call(lua, 1, 1);
        call->script->controller = luaL_ref(lua, LUA_REGISTRYINDEX);
        remove_global(lua, "setmetatable");
        remove_global(lua, "getmetatable");
        lua_rawgeti(lua, LUA_REGISTRYINDEX, call->script->controller);
        lua_getfield(lua, -1, "load");
        if (luaL_loadbufferx(lua, call->argument, call->argument_size, "=script", "t") != LUA_OK) {
            call->failure = "syntax_error";
            return lua_error(lua);
        }
        lua_call(lua, 1, 1);
        return 1;
    }
    static const char *operations[] = {NULL, "register", "run", "callback"};
    lua_rawgeti(lua, LUA_REGISTRYINDEX, call->script->controller);
    lua_getfield(lua, -1, operations[call->operation]);
    lua_pushlstring(lua, call->argument, call->argument_size);
    lua_call(lua, 1, 1);
    return 1;
}

static jbyteArray response(JNIEnv *env, const char *bytes, size_t size, jbyte status) {
    jbyteArray result = (*env)->NewByteArray(env, (jsize)(size + 1));
    if (result != NULL) {
        (*env)->SetByteArrayRegion(env, result, 0, 1, &status);
        if (size > 0 && !(*env)->ExceptionCheck(env)) {
            (*env)->SetByteArrayRegion(env, result, 1, (jsize)size, (const jbyte *)bytes);
        }
    }
    return result;
}

static jbyteArray failure(JNIEnv *env, const char *code) {
    return response(env, code, strlen(code), 1);
}

JNIEXPORT jlong JNICALL
Java_com_minimumviablegrind_millstone_automation_NativeLuaBridge_create(JNIEnv *env, jobject bridge) {
    (void)env;
    (void)bridge;
    Script *script = calloc(1, sizeof(*script));
    if (script == NULL) return 0;
    script->lua = lua_newstate(limited_alloc, script);
    if (script->lua == NULL) {
        free(script);
        return 0;
    }
    script->owner = pthread_self();
    *(Call **)lua_getextraspace(script->lua) = NULL;
    return (jlong)(intptr_t)script;
}

JNIEXPORT jbyteArray JNICALL
Java_com_minimumviablegrind_millstone_automation_NativeLuaBridge_execute(
        JNIEnv *env, jobject bridge, jlong handle, jint operation,
        jbyteArray argument, jbyteArray bootstrap, jobject host) {
    (void)bridge;
    Script *script = (Script *)(intptr_t)handle;
    if (script == NULL || !pthread_equal(script->owner, pthread_self())) return failure(env, "wrong_thread");
    if (operation < 0 || operation > 3 || argument == NULL || host == NULL ||
        (operation == 0 && (bootstrap == NULL || script->controller != 0)) ||
        (operation != 0 && script->controller == 0)) {
        return failure(env, "invalid_native_call");
    }
    jclass host_class = (*env)->GetObjectClass(env, host);
    if (host_class == NULL) return NULL;
    jmethodID host_method = (*env)->GetMethodID(env, host_class, "call", "([B[B)[B");
    (*env)->DeleteLocalRef(env, host_class);
    if (host_method == NULL) return NULL;
    jsize argument_size = (*env)->GetArrayLength(env, argument);
    jsize bootstrap_size = bootstrap == NULL ? 0 : (*env)->GetArrayLength(env, bootstrap);
    jbyte *argument_bytes = argument_size == 0 ? NULL : (*env)->GetByteArrayElements(env, argument, NULL);
    if (argument_size != 0 && argument_bytes == NULL) return NULL;
    jbyte *bootstrap_bytes = bootstrap_size == 0 ? NULL : (*env)->GetByteArrayElements(env, bootstrap, NULL);
    if (bootstrap_size != 0 && bootstrap_bytes == NULL) {
        if (argument_bytes != NULL) (*env)->ReleaseByteArrayElements(env, argument, argument_bytes, JNI_ABORT);
        return NULL;
    }

    Call call = {
        .script = script, .env = env, .host = host, .call = host_method, .operation = operation,
        .argument = argument_bytes == NULL ? "" : (const char *)argument_bytes,
        .argument_size = (size_t)argument_size,
        .bootstrap = bootstrap_bytes == NULL ? "" : (const char *)bootstrap_bytes,
        .bootstrap_size = (size_t)bootstrap_size,
        .instructions_left = INSTRUCTION_LIMIT, .deadline = monotonic_ns() + TIME_LIMIT_NS
    };
    lua_State *lua = script->lua;
    *(Call **)lua_getextraspace(lua) = &call;
    lua_sethook(lua, instruction_hook, LUA_MASKCOUNT, HOOK_STEP);
    lua_pushcfunction(lua, perform);
    int status = lua_pcall(lua, 0, 1, 0);
    lua_sethook(lua, NULL, 0, 0);
    *(Call **)lua_getextraspace(lua) = NULL;
    if (bootstrap_bytes != NULL) (*env)->ReleaseByteArrayElements(env, bootstrap, bootstrap_bytes, JNI_ABORT);
    if (argument_bytes != NULL) (*env)->ReleaseByteArrayElements(env, argument, argument_bytes, JNI_ABORT);

    jbyteArray result;
    if (status == LUA_ERRMEM) {
        result = failure(env, "memory_limit");
    } else if (status != LUA_OK) {
        result = failure(env, call.failure == NULL ? "lua_error" : call.failure);
    } else if (monotonic_ns() >= call.deadline) {
        result = failure(env, "time_limit");
    } else {
        size_t size;
        const char *bytes = lua_type(lua, -1) == LUA_TSTRING ? lua_tolstring(lua, -1, &size) : NULL;
        result = bytes != NULL && size <= MAX_WIRE
            ? response(env, bytes, size, 0) : failure(env, "invalid_result");
    }
    lua_settop(lua, 0);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_minimumviablegrind_millstone_automation_NativeLuaBridge_destroy(
        JNIEnv *env, jobject bridge, jlong handle) {
    (void)env;
    (void)bridge;
    Script *script = (Script *)(intptr_t)handle;
    if (script == NULL || !pthread_equal(script->owner, pthread_self())) return JNI_FALSE;
    lua_close(script->lua);
    free(script);
    return JNI_TRUE;
}
