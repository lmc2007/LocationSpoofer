#pragma once

#include <array>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <random>
#include <vector>

// ProceduralGait / GaitTemplate.sample from upstream main 9581904 MotionRealism.kt.
// Slow phase/cadence variables are computed by the shared Kotlin upstream Session.
// Evaluate each sample here: no Java callback or JVM allocation on SensorService's delivery thread.
namespace motion_gait {
constexpr double pi = 3.14159265358979323846;
/** 标准重力加速度（m/s²）。加速度计含重力、线性加速度不含、重力传感器恒为此值。 */
constexpr double gravity = 9.80665;
using Table = std::array<double, 256>;

inline double bump(double p, double center, double width) {
    double d = std::abs(p - center);
    if (d > 0.5) d = 1 - d;
    return std::exp(-0.5 * (d / width) * (d / width));
}
template<class F> Table zeroMean(F shape) {
    Table table{};
    double mean = 0;
    for (size_t i = 0; i < table.size(); ++i) mean += table[i] = shape(double(i) / table.size());
    mean /= table.size();
    for (double& v : table) v -= mean;
    return table;
}
inline double lookup(const Table& table, double phase) {
    const double pos = (phase - std::floor(phase)) * table.size();
    const size_t i = size_t(pos) % table.size();
    const double f = pos - std::floor(pos);
    return table[i] * (1 - f) + table[(i + 1) % table.size()] * f;
}
inline double hashUnit(uint64_t seed, int64_t n) {
    uint64_t x = seed ^ (uint64_t(n) * uint64_t(-0x61c8864680b583ebLL));
    x = (x ^ (x >> 33)) * uint64_t(-0xae502812aa7333LL);
    x = (x ^ (x >> 33)) * uint64_t(-0x3b314601e57a13adLL);
    x ^= x >> 33;
    return double(x >> 11) / double(uint64_t(1) << 53) * 2 - 1;
}

struct Parameters {
    double steps = 2350;
    double cadence = 165;
    double speed = 0;
    int64_t anchorNs = 0;
    int64_t session = 0;
    int level = 0;
    // Optional upstream template, 64 samples each for x/y/z.
    std::vector<float> gait;
    // [PKR110 适配] 可选陀螺仪模板（同样 64×3），缺省表示用户没录到陀螺仪 → 保持系统原值
    std::vector<float> gyro;
    /**
     * 跨步相位偏移（单位：跨步周期），由 Java 侧每 50ms 刷新：
     * = 每会话固定的起始相位偏移 + 缓慢相位漂移。有了它，录制曲线循环回放时不会
     * 每一轮都从同一个采样点、以同一个周期重复，频域上的周期峰会明显变钝。
     */
    double phaseOffset = 0.0;
    /** 每会话固定的绕竖直轴旋转角（弧度）：手机在口袋里的朝向每次都不一样 */
    double yawRad = 0.0;

    /**
     * 航向快照（度，0..360）：Java 侧每 50ms 随 configure 推一拍（上一拍 → 当前拍），
     * 原生在两拍之间沿短弧线性插值。航向 = 过去 3.5 秒平均位移方向 + 抖动，
     * 全部在 Java 的 RouteEngine 里算好，这里只做插值 —— 保持"Java 算逻辑、原生做改写"的分层。
     * headingValid=false / 快照过期时旋转矢量原样放过（宁要真实姿态，不要陈旧航向）。
     */
    float headingFromDeg = 0.f;
    float headingToDeg = 0.f;
    int64_t headingFromNs = 0;
    int64_t headingToNs = 0;
    bool headingValid = false;
};

/** 旋转矢量/方向传感器（朝向类）：Android NDK 没有 ORIENTATION 的常量（已废弃），用字面量 3 */
inline bool isHeadingSensorType(int32_t type) {
    return type == 11 /* ROTATION_VECTOR */ || type == 15 /* GAME_ROTATION_VECTOR */ ||
           type == 20 /* GEOMAGNETIC_ROTATION_VECTOR */ || type == 3 /* ORIENTATION (deprecated) */;
}

/** 当前模拟航向（度，0..360）；快照无效返回负值，调用方据此原样放过 */
inline double interpolatedHeading(const Parameters& p, int64_t nowNs) {
    if (!p.headingValid || p.headingToNs <= p.headingFromNs) return -1.0;
    if (nowNs - p.headingToNs > 500000000LL) return -1.0;  // 快照超过 500ms 没刷新 ⇒ 通道卡了
    if (nowNs <= p.headingFromNs) return p.headingFromDeg;
    if (nowNs >= p.headingToNs) return p.headingToDeg;
    const double frac = double(nowNs - p.headingFromNs) / double(p.headingToNs - p.headingFromNs);
    // 沿短弧插值：359°→1° 走 2°，而不是倒转 358°
    double diff = std::fmod(double(p.headingToDeg) - double(p.headingFromDeg) + 540.0, 360.0) - 180.0;
    return std::fmod(double(p.headingFromDeg) + diff * frac + 360.0, 360.0);
}

/**
 * 把旋转矢量四元数绕**世界竖直轴**旋转，使设备水平朝向 = targetHeadingDeg。
 *
 * 绕世界竖直轴旋转 δ 只改变水平朝向（任何方位角型度量都恰好平移 δ），俯仰/横滚分毫不动
 * ⇒ 手机在兜里的实际姿势全部保留。现有姿态取自真实事件。
 *
 * 方向自检：旋转矢量→旋转矩阵的旋向约定在实现间有出入，直接算 δ 有翻错方向的风险；
 * 对 +δ/−δ 各算一次结果方位角、取离目标更近的那个 —— 自纠错，不赌约定。
 *
 * @return false = 四元数非法，调用方原样放过
 */
inline bool rotateQuaternionToHeading(float* values, double targetHeadingDeg) {
    const double x = values[0], y = values[1], z = values[2], w = values[3];
    const double normSq = x * x + y * y + z * z + w * w;
    if (!std::isfinite(normSq) || normSq < 1e-6) return false;

    // Android getOrientation 的方位角 = atan2(m01, m11)：设备 Y 轴在水平面上的指向
    auto azimuthOf = [](double qx, double qy, double qz, double qw) {
        const double m01 = 2.0 * (qx * qy - qz * qw);
        const double m11 = 1.0 - 2.0 * (qx * qx + qz * qz);
        return std::atan2(m01, m11) * 180.0 / pi;
    };
    auto normalize180 = [](double deg) { return std::fmod(deg + 540.0, 360.0) - 180.0; };

    const double currentYaw = azimuthOf(x, y, z, w);
    const double target = std::fmod(targetHeadingDeg + 360.0, 360.0);
    const double delta = normalize180(target - currentYaw);

    auto rotatedBy = [&](double sign) {
        const double half = delta * sign * pi / 360.0;  // δ/2（弧度）
        const double sz = std::sin(half), cw = std::cos(half);
        // q' = qz(±δ) ⊗ q，qz 绕世界 Z（竖直）轴
        return std::array<float, 4>{
            static_cast<float>(cw * x - sz * y),
            static_cast<float>(cw * y + sz * x),
            static_cast<float>(cw * z + sz * w),
            static_cast<float>(cw * w - sz * z)
        };
    };

    const auto forward = rotatedBy(1.0);
    const auto backward = rotatedBy(-1.0);
    const double forwardErr = std::abs(normalize180(azimuthOf(forward[0], forward[1], forward[2], forward[3]) - target));
    const double backwardErr = std::abs(normalize180(azimuthOf(backward[0], backward[1], backward[2], backward[3]) - target));
    const auto& chosen = forwardErr <= backwardErr ? forward : backward;
    for (int i = 0; i < 4; ++i) values[i] = chosen[i];
    return true;
}

/** 每个真实度档位对应的逐步力度差异与传感器白噪声（索引 = level） */
inline int clampLevel(int level) { return level >= 0 && level <= 3 ? level : 2; }
inline double levelVariation(int level) {
    static const double kVariations[] = {0, .05, .10, .18};
    return kVariations[clampLevel(level)];
}
inline double levelNoise(int level) {
    static const double kNoise[] = {0, .03, .06, .10};
    return kNoise[clampLevel(level)];
}

/** 与 Kotlin MotionRealism.Session.stepStrength 完全一致的确定性"每步力度差异" */
inline double stepStrength(const Parameters& p, double steps) {
    const int64_t index = int64_t(std::floor(steps));
    return 1 + levelVariation(p.level) * hashUnit(uint64_t(p.session) ^ 0x57E9057EULL, index);
}

/** 跨步相位（含随机偏移），取值 [0,1) 对应模板的 64 个采样点 */
inline double stridePosition(const Parameters& p, double steps) {
    const double stridePhase = steps / 2.0 + p.phaseOffset;
    return (stridePhase - std::floor(stridePhase)) * 64.0;
}

/** 绕竖直轴旋转 (x, y)：只混横向与前向，不动竖直分量（与 Kotlin 侧同式） */
inline void rotateYaw(const Parameters& p, std::array<float, 3>& values) {
    if (p.yawRad == 0.0) return;
    const double c = std::cos(p.yawRad);
    const double s = std::sin(p.yawRad);
    const float x = values[0];
    const float y = values[1];
    values[0] = float(x * c - y * s);
    values[1] = float(x * s + y * c);
}

/** 从一个 192 长模板里按相位插值取三轴值，并套用逐步力度差异 */
template <class Source>
inline std::array<float, 3> sampleTemplate(const Parameters& p, const Source& axisAt, double pos, double strength) {
    const size_t i = size_t(pos) % 64;
    const float f = float(pos - std::floor(pos));
    std::array<float, 3> out{};
    for (size_t a = 0; a < 3; ++a) {
        double sum = 0;
        for (size_t k = 0; k < 64; ++k) sum += axisAt(a, k);
        const float mean = float(sum / 64);
        const float v = axisAt(a, i) * (1 - f) + axisAt(a, (i + 1) % 64) * f;
        out[a] = mean + float((v - mean) * strength);
    }
    return out;
}

inline std::array<float, 3> sample(const Parameters& p, double steps, double gaussianX = 0,
                                 double gaussianY = 0, double gaussianZ = 0) {
    static const Table walkZ = zeroMean([](double t) {
        return bump(t, 0, .045) - .45 * bump(t, .13, .07) + .55 * bump(t, .42, .09) - .65 * bump(t, .72, .13);
    });
    static const Table walkY = zeroMean([](double t) {
        return -.5 * bump(t, .03, .05) + .45 * bump(t, .40, .09) - .15 * bump(t, .75, .15);
    });
    static const Table runZ = zeroMean([](double t) {
        return bump(t, 0, .035) + .55 * bump(t, .16, .09) - .85 * bump(t, .62, .18);
    });
    static const Table runY = zeroMean([](double t) {
        return -.6 * bump(t, .02, .04) + .5 * bump(t, .25, .08);
    });
    const int level = clampLevel(p.level);
    const int64_t index = int64_t(std::floor(steps));
    const double phase = steps - double(index);
    const double strength = stepStrength(p, steps);
    std::array<float, 3> out{};
    if (p.gait.size() == 192) {
        // 录制的步态曲线：按跨步相位循环回放，叠加每会话起始相位与缓慢漂移
        out = sampleTemplate(p, [&](size_t a, size_t k) { return p.gait[a * 64 + k]; },
                             stridePosition(p, steps), strength);
    } else {
        const bool running = p.speed >= 2.2;
        const double amplitude = running ? 6 + 1.5 * p.speed : 2 + p.speed;
        const double side = index % 2 == 0 ? 1 : -1;
        const double lateral = .12 * amplitude * std::sin(pi * steps) + .1 * amplitude * side * bump(phase, .02, .05);
        out = {float(strength * lateral),
               float(strength * .35 * amplitude * lookup(running ? runY : walkY, phase)),
               float(std::max(0.0, gravity + strength * amplitude * lookup(running ? runZ : walkZ, phase)))};
    }
    rotateYaw(p, out);
    const double gaussian[] = {gaussianX, gaussianY, gaussianZ};
    for (size_t a = 0; a < 3; ++a) out[a] += float(gaussian[a] * levelNoise(level));
    return out;
}

/**
 * 陀螺仪回放：与加速度计共用同一份相位（含同一份偏移与旋转），
 * 这样 `accel / gyro` 的相关性检查才不会被自己人拆穿。
 * 模板里没录陀螺仪（p.gyro 为空）时返回 false，调用方保持系统原值不动。
 */
inline bool sampleGyro(const Parameters& p, double steps, std::array<float, 3>& out,
                       double gaussianX = 0, double gaussianY = 0, double gaussianZ = 0) {
    if (p.gyro.size() != 192) return false;
    out = sampleTemplate(p, [&](size_t a, size_t k) { return p.gyro[a * 64 + k]; },
                         stridePosition(p, steps), stepStrength(p, steps));
    rotateYaw(p, out);
    // 陀螺仪噪声量纲是 rad/s，比加速度计小一个量级
    const double sigma = levelNoise(clampLevel(p.level)) * 0.5;
    const double gaussian[] = {gaussianX, gaussianY, gaussianZ};
    for (size_t a = 0; a < 3; ++a) out[a] += float(gaussian[a] * sigma);
    return true;
}

/**
 * 去重力的线性加速度（m/s²）：`linear = accelerometer - gravity`。
 *
 * 现代计步 / 反作弊栈判峰用的就是这个通道（[PKR110 适配] 实测校园跑类 App 订阅的是
 * TYPE_LINEAR_ACCELERATION 而不是 TYPE_ACCELEROMETER，只改后者等于没改）。
 * 这里直接从同一份波形减去重力，保证两个通道在数值上自洽 —— 交叉校验不会露馅。
 */
inline std::array<float, 3> sampleLinear(const Parameters& p, double steps, double gaussianX = 0,
                                         double gaussianY = 0, double gaussianZ = 0) {
    auto values = sample(p, steps, gaussianX, gaussianY, gaussianZ);
    values[2] -= float(gravity);
    return values;
}
} // namespace motion_gait
