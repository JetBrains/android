/*
 * Copyright (C) 2021 The Android Open Source Project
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

#include "agent.h"

#include <netinet/in.h>
#include <netinet/tcp.h>
#include <sys/un.h>
#include <unistd.h>
#include <sys/system_properties.h>

#include <cassert>
#include <chrono>
#include <cstdlib>
#include <cstring>

#include "accessors/agent_context.h"
#include "flags.h"
#include "log.h"
#include "session_environment.h"

namespace screensharing {

using namespace std;
using namespace std::chrono;

const char ATTRIBUTION_TAG[] = "studio.screen.sharing";

namespace {

constexpr int CHANNEL_HEADER_LENGTH = 20;
constexpr duration SOCKET_WRITE_TIMEOUT = 10s;

int CreateAndConnectSocket(const string& socket_name) {
  int socket_fd = socket(AF_UNIX, SOCK_STREAM, 0);
  if (socket_fd < 0) {
    Log::Fatal(SOCKET_CONNECTIVITY_ERROR, "Failed to create a socket");
  }
  int old_flags = fcntl(socket_fd, F_GETFL);
  fcntl(socket_fd, F_SETFL, old_flags | O_NONBLOCK);

  sockaddr_un address = { AF_UNIX, "" };
  // An abstract socket address is distinguished by a null byte in front of the socket name
  // and doesn't need a null terminator. See https://man7.org/linux/man-pages/man7/unix.7.html.
  if (socket_name.size() > sizeof(address.sun_path) - 2) {
    Log::Fatal(SOCKET_CONNECTIVITY_ERROR, "Socket name \"%s\" is too long", socket_name.c_str());
  }
  strncpy(address.sun_path + 1, socket_name.c_str(), sizeof(address.sun_path) - 2);
  int len = sizeof(sa_family_t) + 1 + socket_name.size();
  int ret = connect(socket_fd, (const struct sockaddr*) &address, len);
  if (ret < 0) {
    close(socket_fd);
    Log::Fatal(SOCKET_CONNECTIVITY_ERROR, "Failed to connect to socket \"%s\" - %s", socket_name.c_str(), strerror(errno));
  }
  return socket_fd;
}

[[noreturn]] void InvalidCommandLineArgument(const string& arg) {
  Log::Fatal(INVALID_COMMAND_LINE, "Invalid command line argument: \"%s\"", arg.c_str());
}

class VideoEncoderSelector {
public:
  static CodecInfo* SelectVideoEncoder(Jni jni, string* codec_name, int32_t flags) {
    return VideoEncoderSelector(jni).Select(codec_name, flags);
  }

private:
  explicit VideoEncoderSelector(Jni jni)
      : jni_(jni),
        codec_info_class_(jni_.GetClass("com/android/tools/screensharing/CodecInfo")),
        select_video_encoder_method_(codec_info_class_.GetStaticMethod(
            "selectVideoEncoderForType", "(Ljava/lang/String;)Lcom/android/tools/screensharing/CodecInfo;")),
        name_field_(codec_info_class_.GetFieldId("name", "Ljava/lang/String;")),
        max_width_field_(codec_info_class_.GetFieldId("maxWidth", "I")),
        max_height_field_(codec_info_class_.GetFieldId("maxHeight", "I")),
        width_alignment_field_(codec_info_class_.GetFieldId("widthAlignment", "I")),
        height_alignment_field_(codec_info_class_.GetFieldId("heightAlignment", "I")),
        max_frame_rate_field_(codec_info_class_.GetFieldId("maxFrameRate", "I")),
        hardware_accelerated_field_(codec_info_class_.GetFieldId("hardwareAccelerated", "Z")) {
  }

  CodecInfo* Select(string* codec_name, int32_t flags) {
    string mime_type;
    CodecInfo* codec_info;
    if (codec_name->empty()) {
      *codec_name = "vp8";
      mime_type = "video/x-vnd.on2.vp8";
      codec_info = SelectForMimeType(mime_type);
      if ((flags & ALLOW_AVC_ENCODING) != 0 && (codec_info == nullptr || !codec_info->hardware_accelerated)) {
        CodecInfo* avc_info = SelectForMimeType("video/avc");
        if (avc_info != nullptr && avc_info->hardware_accelerated) {
          delete codec_info;
          codec_info = avc_info;
          *codec_name = "avc";
          mime_type = "video/avc";
        } else {
          delete avc_info;
        }
      }
    } else {
      mime_type = (codec_name->compare(0, 2, "vp") == 0 ? "video/x-vnd.on2." : "video/") + *codec_name;
      codec_info = SelectForMimeType(mime_type);
    }
    if (codec_info == nullptr) {
      Log::Fatal(VIDEO_ENCODER_NOT_FOUND, "No video encoder is available for %s", mime_type.c_str());
    }
    Log::I("Using %s video encoder with %dx%d max resolution%s",
           codec_info->name.c_str(), codec_info->max_resolution.width, codec_info->max_resolution.height,
           codec_info->hardware_accelerated ? " and hardware acceleration" : "");
    return codec_info;
  }

  CodecInfo* SelectForMimeType(const string& mime_type) {
    JObject codec_info = codec_info_class_.CallStaticObjectMethod(jni_, select_video_encoder_method_, JString(jni_, mime_type).ref());
    if (codec_info.IsNull()) {
      return nullptr;
    }
    JString jname = JString(codec_info.GetObjectField(name_field_));
    string codec_name = jname.IsNull() ? "<unnamed>" : jname.GetValue();
    int max_width = codec_info.GetIntField(max_width_field_);
    int max_height = codec_info.GetIntField(max_height_field_);
    int width_alignment = codec_info.GetIntField(width_alignment_field_);
    int height_alignment = codec_info.GetIntField(height_alignment_field_);
    int max_frame_rate = codec_info.GetIntField(max_frame_rate_field_);
    bool hardware_accelerated = codec_info.GetBooleanField(hardware_accelerated_field_);
    return new CodecInfo(mime_type, codec_name, Size(max_width, max_height), Size(width_alignment, height_alignment), max_frame_rate,
                         hardware_accelerated);
  }

  Jni jni_;
  JClass codec_info_class_;
  jmethodID select_video_encoder_method_;
  jfieldID name_field_;
  jfieldID max_width_field_;
  jfieldID max_height_field_;
  jfieldID width_alignment_field_;
  jfieldID height_alignment_field_;
  jfieldID max_frame_rate_field_;
  jfieldID hardware_accelerated_field_;
};

void WriteVideoChannelHeader(const string& codec_name, SocketWriter* writer) {
  string buf;
  int buf_size = 1 + CHANNEL_HEADER_LENGTH;
  buf.reserve(buf_size);  // Single-byte channel marker followed by header.
  buf.push_back('V');  // Video channel marker.
  buf.append(codec_name);
  // Pad with spaces to the fixed length.
  while (buf.length() < buf_size) {
    buf.insert(buf.end(), ' ');
  }
  auto res = writer->Write(buf.c_str(), buf_size);
  if (res == SocketWriter::Result::TIMEOUT) {
    Log::Fatal(SOCKET_IO_ERROR, "Timed out writing video channel header");
  } else if (res == SocketWriter::Result::DISCONNECTED) {
    Log::Fatal(SOCKET_IO_ERROR, "Disconnected while writing video channel header");
  }
}

int GetFeatureLevel() {
  int api_level = android_get_device_api_level();
  char codename[PROP_VALUE_MAX] = { 0 };
  if (__system_property_get("ro.build.version.codename", codename) < 1) {
    Log::I("API level: %d, feature level: %d", api_level, api_level);
    return api_level;
  }
  int feature_level =  *codename == '\0' || strcmp(codename, "REL") == 0 ? api_level : api_level + 1;
  Log::I("API level: %d, feature level: %d, codename: \"%s\"", api_level, feature_level, codename);
  return feature_level;
}

string GetSystemProperty(const char* property) {
  char result[PROP_VALUE_MAX] = { 0 };
  if (__system_property_get(property, result) < 1) {
    return "";
  }
  Log::D("GetSystemProperty: %s=\"%s\"", property, result);
  return result;
}

// Checks if the "ro.build.characteristics" system property contains the given string.
bool HasBuildCharacteristic(const char* characteristic, const string& build_characteristics) {
  auto len = strlen(characteristic);
  string::size_type p = 0;
  while (true) {
    if (build_characteristics.compare(p, len, characteristic) == 0) {
      auto end = p + len;
      if (build_characteristics.length() == end || build_characteristics[end] == ',') {
        Log::D("Agent::HasBuildCharacteristic(\"%s\", \"%s\") returned true", characteristic, build_characteristics.c_str());
        return true;
      }
    }
    p = build_characteristics.find(',', p);
    if (p == string::npos) {
      break;
    }
    ++p;
  }
  Log::D("Agent::HasBuildCharacteristic(\"%s\", \"%s\") returned false", characteristic, build_characteristics.c_str());
  return false;
}

string GetBuildCharacteristics() {
  char result[PROP_VALUE_MAX] = { 0 };
  if (__system_property_get("ro.build.characteristics", result) < 1) {
    return "";
  }
  return result;
}

}  // namespace

void Agent::Initialize(const vector<string>& args) {
  for (int i = 1; i < args.size(); i++) {
    const string& arg = args[i];
    if (arg.rfind("--socket=", 0) == 0) {
      socket_name_ = arg.substr(sizeof("--socket=") - 1, arg.size());
    } else if (arg.rfind("--log=", 0) == 0) {
      auto value = arg.substr(sizeof("--log=") - 1, arg.size());
      if (value == "verbose") {
        Log::SetLevel(Log::Level::VERBOSE);
      } else if (value == "debug") {
        Log::SetLevel(Log::Level::DEBUG);
      } else if (value == "info") {
        Log::SetLevel(Log::Level::INFO);
      } else if (value == "warn") {
        Log::SetLevel(Log::Level::WARN);
      } else if (value == "error") {
        Log::SetLevel(Log::Level::ERROR);
      } else {
        InvalidCommandLineArgument(arg);
      }
    } else if (arg.rfind("--max_size=", 0) == 0) {
      char* ptr;
      auto w = strtoul(arg.c_str() + sizeof("--max_size=") - 1, &ptr, 10);
      auto h = *ptr == ',' ? strtoul(ptr + 1, &ptr, 10) : 0;
      if (*ptr != '\0' || w <= 0 || numeric_limits<int32_t>::max() < w || h <= 0 || numeric_limits<int32_t>::max() < h) {
        InvalidCommandLineArgument(arg);
      }
      max_video_resolution_.width = w;
      max_video_resolution_.height = h;
    } else if (arg.rfind("--orientation=", 0) == 0) {
      char* ptr;
      auto orientation = strtoul(arg.c_str() + sizeof("--orientation=") - 1, &ptr, 10);
      if (*ptr != '\0') {
        InvalidCommandLineArgument(arg);
      }
      initial_video_orientation_ = orientation & 0x03;
    } else if (arg.rfind("--flags=", 0) == 0) {
      char* ptr;
      flags_ = strtoul(arg.c_str() + sizeof("--flags=") - 1, &ptr, 10);
      if (*ptr != '\0') {
        InvalidCommandLineArgument(arg);
      }
    } else if (arg.rfind("--max_bit_rate=", 0) == 0) {
      char* ptr;
      max_bit_rate_ = strtoul(arg.c_str() + sizeof("--max_bit_rate=") - 1, &ptr, 10);
      if (*ptr != '\0') {
        InvalidCommandLineArgument(arg);
      }
    } else if (arg.rfind("--codec=", 0) == 0) {
      codec_name_ = arg.substr(sizeof("--codec=") - 1, arg.size());
    } else if (!arg.empty()) {  // For some unclear reason some command line arguments are empty strings.
      InvalidCommandLineArgument(arg);
    }
  }

  feature_level_ = GetFeatureLevel();
  string build_characteristics = GetSystemProperty("ro.build.characteristics");
  device_type_ = HasBuildCharacteristic("glasses", build_characteristics) ? DeviceType::GLASSES :
                 HasBuildCharacteristic("watch", build_characteristics) ? DeviceType::WATCH :
                 HasBuildCharacteristic("xr", build_characteristics) || (flags_ & DEVICE_IS_XR)? DeviceType::XR :
                 DeviceType::GENERIC;
  Log::D("Device type: %d", device_type_);
}

void Agent::Run(const vector<string>& args) {
  main_thread_id_ = this_thread::get_id();
  Initialize(args);
  Jni jni = Jvm::GetJni();
  AgentContext::Initialize(jni);

  assert(display_streamers_.empty());
  int video_socket_fd = CreateAndConnectSocket(socket_name_);
  video_socket_writer_ = new SocketWriter(video_socket_fd, "video", duration_cast<milliseconds>(SOCKET_WRITE_TIMEOUT).count());
  if (feature_level_ >= 31) {
    int audio_socket_fd = CreateAndConnectSocket(socket_name_);
    audio_socket_writer_ = new SocketWriter(audio_socket_fd, "audio", duration_cast<milliseconds>(SOCKET_WRITE_TIMEOUT).count());
    char channel_marker = 'A';
    audio_socket_writer_->Write(&channel_marker, sizeof(channel_marker));  // Audio channel marker.
  }
  control_socket_fd_ = CreateAndConnectSocket(socket_name_);
  controller_ = new Controller(control_socket_fd_);

  struct sigaction action = { .sa_handler = SighupHandler };
  int res = sigaction(SIGHUP, &action, nullptr);
  if (res < 0) {
    Log::E("Unable to set SIGHUP handler - sigaction returned %d", res);
  }

  codec_info_ = VideoEncoderSelector::SelectVideoEncoder(jni, &codec_name_, flags_);
  WriteVideoChannelHeader(codec_name_, video_socket_writer_);

  auto ret = display_streamers_.try_emplace(
      PRIMARY_DISPLAY_ID,
      PRIMARY_DISPLAY_ID, codec_info_, max_video_resolution_, initial_video_orientation_, max_bit_rate_, video_socket_writer_);
  primary_display_streamer_ = &ret.first->second;

  if (audio_socket_writer_ != nullptr && (flags_ & STREAM_AUDIO) != 0) {
    audio_streamer_ = new AudioStreamer(audio_socket_writer_);
    audio_streamer_->Start();
  }

  Log::D("Created video and control sockets");
  if ((flags_ & START_VIDEO_STREAM) != 0) {
    primary_display_streamer_->Start();
  }
  controller_->Run();
  Shutdown();
}

void Agent::StartVideoStream(int32_t display_id, Size max_video_resolution) {
  DisplayStreamer* display_streamer;
  bool created;
  if (display_id == PRIMARY_DISPLAY_ID) {
    display_streamer = primary_display_streamer_;
    created = false;
  } else {
    assert(this_thread::get_id() == main_thread_id_);
    auto ret = display_streamers_.try_emplace(
        display_id,
        display_id, codec_info_, max_video_resolution, DisplayStreamer::CURRENT_DISPLAY_ORIENTATION,
        primary_display_streamer_->bit_rate(), video_socket_writer_);
    display_streamer = &ret.first->second;
    created = ret.second;
  }
  if (!created) {
    display_streamer->SetMaxVideoResolution(max_video_resolution);
  }
  display_streamer->Start();
}

void Agent::StopVideoStream(int32_t display_id) {
  assert(this_thread::get_id() == main_thread_id_);
  auto it = display_streamers_.find(display_id);
  if (it != display_streamers_.end()) {
    DisplayStreamer& display_streamer = it->second;
    display_streamer.Stop();
    if (display_id != PRIMARY_DISPLAY_ID) {
      display_streamers_.erase(it);
    }
  }
}

void Agent::SetVideoOrientation(int32_t display_id, int32_t orientation) {
  if (display_id == PRIMARY_DISPLAY_ID) {
    primary_display_streamer_->SetVideoOrientation(orientation);
  } else {
    assert(this_thread::get_id() == main_thread_id_);
    auto it = display_streamers_.find(display_id);
    if (it != display_streamers_.end()) {
      DisplayStreamer& display_streamer = it->second;
      display_streamer.SetVideoOrientation(orientation);
    }
  }
}

void Agent::SetMaxVideoResolution(int32_t display_id, Size max_video_resolution) {
  assert(this_thread::get_id() == main_thread_id_);
  auto it = display_streamers_.find(display_id);
  if (it != display_streamers_.end()) {
    DisplayStreamer& display_streamer = it->second;
    display_streamer.SetMaxVideoResolution(max_video_resolution);
  }
}

void Agent::StartAudioStream() {
  if (audio_socket_writer_ != nullptr && audio_streamer_ == nullptr) {
    audio_streamer_ = new AudioStreamer(audio_socket_writer_);
    audio_streamer_->Start();
  }
}

void Agent::StopAudioStream() {
  if (audio_streamer_ != nullptr) {
    audio_streamer_->Stop();
    delete audio_streamer_;
    audio_streamer_ = nullptr;
  }
}

DisplayInfo Agent::GetDisplayInfo(int32_t display_id) {
  assert(this_thread::get_id() == main_thread_id_);
  auto it = display_streamers_.find(display_id);
  if (it != display_streamers_.end()) {
    DisplayStreamer& display_streamer = it->second;
    return display_streamer.GetDisplayInfo();
  }
  return DisplayManager::GetDisplayInfo(Jvm::GetJni(), display_id);
}

SessionEnvironment& Agent::GetSessionEnvironment() {
  assert(!shutting_down_);
  unique_lock lock(environment_mutex_);
  if (session_environment_ == nullptr) {
    session_environment_ = new SessionEnvironment((flags_ & TURN_OFF_DISPLAY_WHILE_MIRRORING) != 0);
  }
  return *session_environment_;
}

void Agent::RestoreEnvironment() {
  unique_lock lock(environment_mutex_);
  Log::D("Restoring environment");
  delete session_environment_;
  session_environment_ = nullptr;
}

void Agent::SighupHandler(int signal_number) {
  controller_->StopReceivingCommands();  // Stopping controller triggers an orderly shutdown.
}

void Agent::Shutdown() {
  if (this_thread::get_id() == main_thread_id_) {
    if (!shutting_down_.exchange(true)) {
      Log::D("Shutting down");
      AgentContext::StopMainLooper();
      if (controller_ != nullptr) {
        controller_->Shutdown();
      }
      RestoreEnvironment();
      DisplayManager::RemoveAllDisplayListeners();
      for (auto& it: display_streamers_) {
        it.second.Stop();
      }
      if (audio_streamer_ != nullptr) {
        audio_streamer_->Stop();
      }
      if (video_socket_writer_ != nullptr) {
        Log::D("Shutting down video socket");
        shutdown(video_socket_writer_->socket_fd(), SHUT_RDWR);
      }
      if (audio_socket_writer_ != nullptr) {
        Log::D("Shutting down audio socket");
        shutdown(audio_socket_writer_->socket_fd(), SHUT_RDWR);
      }
    }
    Jvm::Exit(exit_code_);
  } else {
    // Stopping Controller and shutting down control socket makes Shutdown to be called again on the main thread.
    controller_->StopReceivingCommands();
    Log::D("Shutting down control socket");
    if (shutdown(control_socket_fd_, SHUT_RDWR) != 0) {
      Log::E("Failed to shut down control socket - %s", strerror(errno));
    }
  }
}

[[noreturn]] void Agent::ErrorShutdown(int32_t exit_code) {
  int32_t success = EXIT_SUCCESS;
  exit_code_.compare_exchange_strong(success, exit_code);
  Shutdown();
  throw EmergencyShutdownException();
}

const string& Agent::device_manufacturer() {
  if (device_manufacturer_ == "<uninitialized>") {
    device_manufacturer_ = GetSystemProperty("ro.product.manufacturer");
    Log::D("Device manufacturer: \"%s\"", device_manufacturer_.c_str());
  }
  return device_manufacturer_;
}

thread::id Agent::main_thread_id_;
std::atomic_int32_t Agent::exit_code_(EXIT_SUCCESS);
int32_t Agent::feature_level_(0);
DeviceType Agent::device_type_(DeviceType::GENERIC);
string Agent::device_manufacturer_("<uninitialized>");
string Agent::socket_name_("screen-sharing-agent");
Size Agent::max_video_resolution_(numeric_limits<int32_t>::max(), numeric_limits<int32_t>::max());
int32_t Agent::initial_video_orientation_(-1);
int32_t Agent::max_bit_rate_(0);
string Agent::codec_name_;
CodecInfo* Agent::codec_info_(nullptr);
int32_t Agent::flags_(0);
SocketWriter* Agent::video_socket_writer_(nullptr);
SocketWriter* Agent::audio_socket_writer_(nullptr);
int Agent::control_socket_fd_(-1);
map<int32_t, DisplayStreamer> Agent::display_streamers_;
DisplayStreamer* Agent::primary_display_streamer_(nullptr);
AudioStreamer* Agent::audio_streamer_(nullptr);
Controller* Agent::controller_(nullptr);
mutex Agent::environment_mutex_;
SessionEnvironment* Agent::session_environment_(nullptr);  // GUARDED_BY(environment_mutex_)
atomic_bool Agent::shutting_down_(false);

}  // namespace screensharing
