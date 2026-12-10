# Build the pinned upstream RHVoice engine with this app's custom JNI bridge.
LOCAL_PATH := $(call my-dir)

RHVOICE_ROOT := $(LOCAL_PATH)/upstream
RHVOICE_SRC := $(RHVOICE_ROOT)/src
RHVOICE_CORE := $(RHVOICE_SRC)/core
RHVOICE_HTS := $(RHVOICE_SRC)/hts_engine
RHVOICE_BOOST := $(if $(RHVOICE_BOOST_INCLUDE_DIR),$(RHVOICE_BOOST_INCLUDE_DIR),$(LOCAL_PATH)/external/boost/include)

RHVOICE_INCLUDES := \
    $(RHVOICE_SRC)/include \
    $(RHVOICE_SRC)/third-party/utf8 \
    $(RHVOICE_SRC)/third-party/rapidxml \
    $(RHVOICE_HTS) \
    $(RHVOICE_BOOST)

# Keep the Gate 1 validated RHVoice configuration. In particular, do not
# define HTS_EMBEDDED: the tested CLB output clipped with that macro enabled.
RHVOICE_DEFINES := \
    -DANDROID \
    -DENABLE_PKG=0 \
    -DENABLE_SONIC=0 \
    -DPACKAGE=\"RHVoice\" \
    -DVERSION=\"1.19.6\" \
    -DDATA_PATH=\"\" \
    -DCONFIG_PATH=\"\" \
    -DMAX_VOLUME=MAX_MAX_VOLUME \
    -DDEFAULT_PUNCTUATION_MODE=RHVoice_punctuation_some \
    -DMAX_RATE=3

# HTS engine is compiled as a static library and linked into RHVoice_jni.
include $(CLEAR_VARS)
LOCAL_MODULE := rhvoice_hts_static
LOCAL_MODULE_TAGS := optional
LOCAL_C_INCLUDES := $(RHVOICE_INCLUDES)
LOCAL_SRC_FILES := $(patsubst $(LOCAL_PATH)/%, %, $(wildcard $(RHVOICE_HTS)/HTS_*.c))
LOCAL_CFLAGS += $(RHVOICE_DEFINES) -O2 -fPIC
LOCAL_EXPORT_C_INCLUDES := $(RHVOICE_INCLUDES)
include $(BUILD_STATIC_LIBRARY)

# Build the complete upstream synthesis core. emoji_data.cpp and unidata.cpp
# are included by emoji.cpp and unicode.cpp respectively and must not be
# compiled as separate translation units.
include $(CLEAR_VARS)
LOCAL_MODULE := rhvoice_core_static
LOCAL_MODULE_TAGS := optional
LOCAL_C_INCLUDES := $(RHVOICE_INCLUDES)
LOCAL_SRC_FILES := $(patsubst $(LOCAL_PATH)/%, %, $(filter-out $(RHVOICE_CORE)/emoji_data.cpp $(RHVOICE_CORE)/unidata.cpp, $(wildcard $(RHVOICE_CORE)/*.cpp)))
LOCAL_CPPFLAGS += $(RHVOICE_DEFINES) -std=c++14 -fexceptions -frtti -O2 -fPIC
LOCAL_CFLAGS += $(RHVOICE_DEFINES) -fexceptions -O2 -fPIC
LOCAL_EXPORT_C_INCLUDES := $(RHVOICE_INCLUDES)
include $(BUILD_STATIC_LIBRARY)

# Keep the app-specific JNI contract; do not use upstream's Android TTS JNI.
include $(CLEAR_VARS)
LOCAL_MODULE := RHVoice_jni
LOCAL_MODULE_TAGS := optional
LOCAL_C_INCLUDES := $(RHVOICE_INCLUDES)
LOCAL_SRC_FILES := jni_rhvoice.cpp upstream/src/lib/lib.cpp
LOCAL_CPPFLAGS += $(RHVOICE_DEFINES) -std=c++14 -fexceptions -frtti -O2 -fPIC
LOCAL_WHOLE_STATIC_LIBRARIES := rhvoice_core_static rhvoice_hts_static
LOCAL_LDLIBS += -llog -lm
LOCAL_LDFLAGS += -Wl,-z,max-page-size=16384 -Wl,--build-id=none
include $(BUILD_SHARED_LIBRARY)
