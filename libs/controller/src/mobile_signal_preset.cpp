#include "mobile_signal_preset.h"
#ifdef QIANLIMU_RTC_PRESET
#include "qianlimu_rtc_profile.h"
#endif

namespace crossdesk::mobile_controller {

std::string SignalServicePreset() {
#ifdef QIANLIMU_RTC_PRESET
  return std::string(qianlimu::rtc::kHost) + ":" +
         std::to_string(qianlimu::rtc::kSignalPort);
#else
  return {};
#endif
}

}
