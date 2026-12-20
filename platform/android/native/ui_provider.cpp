// Android provider for the framework's ui.v1 contract (nil.std.ui).
//
// Linked ahead of libnil.a, whose own provider member is then never loaded:
// this file defines every symbol that member would. Checks, limits and error
// text follow the GTK, Win32 and AppKit providers.
//
// The program runs on its own thread. Android views belong to the main thread,
// so Ui.java performs each operation there and waits. State that does not need
// a view (tree, flags, placement) is answered here. Events arrive on the main
// thread and wait in an Inbox; no application code runs on the main thread.
#include "ui_provider.hpp"

#include "ui_controls.hpp"
#include "ui_image.hpp"
#include "ui_layout.hpp"
#include "ui_runtime.hpp"
#include "ui_runtime_shared.hpp"

#include <deque>
#include <map>
#include <mutex>
#include <set>
#include <thread>
#include <vector>

namespace ny::ui {
namespace {
constexpr int max_depth = 64;

JavaVM *machine = nullptr;
jclass bridge = nullptr;
struct Methods {
  jmethodID window, widget, place, size, image, text, read_text, number, read, activate, remove,
      items, range, hint, menus, dialog, dismiss, copy, paste, link;
} methods;

// Codes shared with Ui.java.
const std::map<std::string, jint> property_codes = {
    {"visible", 0}, {"sensitive", 1}, {"hexpand", 2}, {"vexpand", 3}, {"checked", 4},
    {"spacing", 5}, {"margin_start", 6}, {"margin_end", 7}, {"margin_top", 8},
    {"margin_bottom", 9}, {"focus", 10}, {"width", 11}, {"height", 12},
    {"scroll_y", 13}, {"scroll_max", 14}, {"selected", 15}, {"value", 16}};
jint code(const std::string &property) { return property_codes.at(property); }

struct Inbox {
  std::mutex mutex;
  std::deque<Event> events;
  std::size_t bytes = 0;
  std::set<std::int64_t> failed; // Windows that lost an event.
};
struct Route { std::shared_ptr<Inbox> inbox; std::int64_t window; Kind kind; bool dialog; };
std::mutex routes_mutex;
std::map<std::int64_t, Route> &routes() { static auto *value = new std::map<std::int64_t, Route>; return *value; }

// One call into Ui.java. A local frame per call matters: the program is one
// native call that may never return, so nothing else would free its references.
class Call {
public:
  Call() {
    if (!machine) return;
    if (machine->GetEnv(reinterpret_cast<void **>(&env_), JNI_VERSION_1_6) != JNI_OK) {
      if (machine->AttachCurrentThread(&env_, nullptr) != JNI_OK) { env_ = nullptr; return; }
      attached_ = true;
    }
    if (env_->PushLocalFrame(8) != 0) { env_->ExceptionClear(); detach(); env_ = nullptr; }
  }
  ~Call() { if (env_) { env_->PopLocalFrame(nullptr); detach(); } }
  Call(const Call &) = delete;
  Call &operator=(const Call &) = delete;

  jbyteArray bytes(const std::string &text) {
    if (!env_) return nullptr;
    auto value = env_->NewByteArray(static_cast<jsize>(text.size()));
    if (value) env_->SetByteArrayRegion(value, 0, static_cast<jsize>(text.size()),
                                        reinterpret_cast<const jbyte *>(text.data()));
    return value;
  }
  template <class... Arguments> Result number(jmethodID method, Arguments... arguments) {
    if (!env_ || env_->ExceptionCheck()) return broken();
    const auto value = env_->CallStaticLongMethod(bridge, method, arguments...);
    return env_->ExceptionCheck() ? broken() : success(value);
  }
  Result text(jmethodID method, std::int64_t handle) {
    if (!env_) return broken();
    const auto value = static_cast<jbyteArray>(
        env_->CallStaticObjectMethod(bridge, method, static_cast<jlong>(handle)));
    if (env_->ExceptionCheck() || !value) return broken();
    Result result;
    result.text.resize(static_cast<std::size_t>(env_->GetArrayLength(value)));
    env_->GetByteArrayRegion(value, 0, static_cast<jsize>(result.text.size()),
                             reinterpret_cast<jbyte *>(&result.text[0]));
    return result;
  }

private:
  Result broken() {
    if (env_ && env_->ExceptionCheck()) { env_->ExceptionDescribe(); env_->ExceptionClear(); }
    return failure("Android could not complete the operation; see logcat");
  }
  void detach() { if (attached_) machine->DetachCurrentThread(); }
  JNIEnv *env_ = nullptr;
  bool attached_ = false;
};

void JNICALL receive(JNIEnv *env, jclass, jlong handle, jint kind, jboolean checked, jint value, jbyteArray text) {
  Route route;
  {
    std::lock_guard<std::mutex> lock(routes_mutex);
    const auto found = routes().find(handle);
    if (found == routes().end()) return; // Destroyed while the event was in flight.
    route = found->second;
    if (route.dialog) routes().erase(found); // A dialog answers once.
  }
  Event event{kind, handle, route.window, checked ? 1 : 0, {}, value};
  if (text) {
    event.text.resize(static_cast<std::size_t>(env->GetArrayLength(text)));
    env->GetByteArrayRegion(text, 0, static_cast<jsize>(event.text.size()),
                            reinterpret_cast<jbyte *>(&event.text[0]));
  }
  std::lock_guard<std::mutex> lock(route.inbox->mutex);
  if (route.kind == Kind::text_area || kind == 8) event.text = normalize_lines(event.text);
  if (replaces_last(kind, route.kind)) {
    // Only the last of an unread run of changes, as on the desktop providers.
    auto &events = route.inbox->events;
    if (!events.empty() && events.back().kind == kind && events.back().target == handle) {
      route.inbox->bytes -= events.back().text.size(); events.pop_back();
    }
  }
  if (route.inbox->events.size() >= max_events || !valid_text(event.text) ||
      event.text.size() > max_event_text_bytes - route.inbox->bytes) {
    route.inbox->failed.insert(route.window);
    return;
  }
  route.inbox->bytes += event.text.size();
  route.inbox->events.push_back(std::move(event));
}

// Reduce the widest tracks first, so that short controls keep their size and
// long text wraps. Desktop providers let content overflow instead.
void shrink(std::vector<layout::Pixel> &sizes, layout::Pixel available) {
  std::vector<layout::Pixel> order(sizes);
  std::sort(order.begin(), order.end());
  layout::Pixel remaining = std::max<layout::Pixel>(available, 0), limit = 0;
  for (std::size_t index = 0; index < order.size(); ++index) {
    limit = remaining / static_cast<layout::Pixel>(order.size() - index);
    if (order[index] > limit) break;
    remaining -= order[index];
    limit = order[index];
  }
  for (auto &size : sizes) size = std::min(size, limit);
}

// items holds start, span, natural and expand for each visible child. Returns
// the natural total, then a position and size for each. available < 0 asks
// for the natural arrangement only.
jintArray JNICALL arrange(JNIEnv *env, jclass, jintArray packed, jint spacing, jint available) {
  std::vector<jint> values(static_cast<std::size_t>(env->GetArrayLength(packed)));
  env->GetIntArrayRegion(packed, 0, static_cast<jsize>(values.size()), values.data());
  std::vector<jint> output{0};
  try {
    std::vector<layout::Item> items;
    for (std::size_t index = 0; index + 3 < values.size(); index += 4)
      items.push_back({values[index], values[index + 1], std::max(0, values[index + 2]), values[index + 3] != 0, true});
    auto axis = layout::arrange(items, spacing, std::max(0, available));
    output[0] = static_cast<jint>(layout::native_extent(axis.natural));
    if (available >= 0 && axis.natural > available) {
      std::vector<std::size_t> used;
      std::vector<layout::Pixel> sizes;
      for (std::size_t track = 0; track < axis.sizes.size(); ++track)
        if (axis.sizes[track] > 0) { used.push_back(track); sizes.push_back(axis.sizes[track]); }
      shrink(sizes, available - spacing * static_cast<layout::Pixel>(used.empty() ? 0 : used.size() - 1));
      layout::Pixel position = 0;
      std::size_t next = 0;
      for (std::size_t track = 0; track < axis.sizes.size(); ++track) {
        axis.positions[track] = position;
        if (next == used.size() || used[next] != track) continue;
        axis.sizes[track] = sizes[next++];
        position += axis.sizes[track] + spacing;
      }
    }
    for (const auto &item : items) {
      output.push_back(static_cast<jint>(layout::native_extent(axis.positions.at(static_cast<std::size_t>(item.start)))));
      output.push_back(static_cast<jint>(layout::native_extent(axis.extent(item.start, item.span))));
    }
  } catch (const std::exception &error) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
    return nullptr;
  }
  auto result = env->NewIntArray(static_cast<jsize>(output.size()));
  if (result) env->SetIntArrayRegion(result, 0, static_cast<jsize>(output.size()), output.data());
  return result;
}
} // namespace

bool bind_android(JavaVM *vm, JNIEnv *env, jclass type) {
  const JNINativeMethod natives[] = {
      {"event", "(JIZI[B)V", reinterpret_cast<void *>(&receive)},
      {"arrange", "([III)[I", reinterpret_cast<void *>(&arrange)}};
  if (env->RegisterNatives(type, natives, 2) != 0) return false;
  const auto find = [&](const char *name, const char *signature) {
    return env->ExceptionCheck() ? nullptr : env->GetStaticMethodID(type, name, signature);
  };
  methods.window = find("window", "(J[B)J");
  methods.widget = find("widget", "(JIJ[BZI)J");
  methods.place = find("place", "(JIIII)J");
  methods.size = find("size", "(JII)J");
  methods.image = find("image", "(J[BII)J");
  methods.text = find("text", "(J[B)J");
  methods.read_text = find("readText", "(J)[B");
  methods.number = find("number", "(JII)J");
  methods.read = find("read", "(JI)J");
  methods.activate = find("activate", "(J)J");
  methods.remove = find("remove", "(J)J");
  methods.items = find("items", "(J[B)J");
  methods.range = find("range", "(JIII)J");
  methods.hint = find("hint", "(JZ[B)J");
  methods.menus = find("menus", "(J[B)J");
  methods.dialog = find("dialog", "(JJI[B[B[B)J");
  methods.dismiss = find("dismiss", "(J)J");
  methods.copy = find("copy", "([B)J");
  methods.paste = find("paste", "(J)J");
  methods.link = find("link", "([B)J");
  if (env->ExceptionCheck()) return false;
  bridge = static_cast<jclass>(env->NewGlobalRef(type));
  machine = vm;
  return bridge != nullptr;
}

struct Context::Impl {
  struct Node {
    Kind kind;
    std::int64_t parent = 0, window = 0;
    std::string text; // An entry's live text is read from its view.
    std::map<std::string, std::int64_t> properties;
    Placement placement;
    int depth = 0;
    std::int64_t image_width = 0, image_height = 0;
    Range range;
    std::string shortcut;
    bool in_menu = false; // A separator whose parent is a menu.
    bool menus_changed = false; // Window only.
    bool menu() const { return in_menu || menu_entry(kind); } // Has no view.
  };
  std::thread::id owner = std::this_thread::get_id();
  std::map<std::int64_t, Node> nodes;
  std::shared_ptr<Inbox> inbox = std::make_shared<Inbox>();
  std::map<std::int64_t, Event> snapshots;
  std::size_t snapshot_bytes = 0, text_bytes = 0;
  std::int64_t image_pixels = 0;

  Result check() const {
    if (owner != std::this_thread::get_id()) return failure("context must be used on its creation thread");
    return success();
  }
  Node *find(std::int64_t handle) {
    const auto found = nodes.find(handle);
    return found == nodes.end() ? nullptr : &found->second;
  }
  static Result bad_handle() { return failure("unknown, closed, or foreign widget handle"); }
  static std::int64_t property(const Node &node, const std::string &name) {
    const auto found = node.properties.find(name);
    return found == node.properties.end() ? 0 : found->second;
  }
  bool effective(const Node *node, const char *name) {
    for (; node; node = find(node->parent)) if (!property(*node, name)) return false;
    return true;
  }
  // The size the widget asks its container for, with the desktop defaults.
  static Result request_size(std::int64_t handle, const Node &node) {
    auto width = property(node, "request_width"), height = property(node, "request_height");
    if (node.kind == Kind::image) {
      const auto extent = image_extent(node.image_width, node.image_height, width, height);
      width = extent.width; height = extent.height;
    } else {
      // -1 leaves a size to the view.
      if (!width) width = node.kind == Kind::text_area ? default_area_width : node.kind == Kind::list ? default_list_width
          : has_range(node.kind) ? default_range_width : node.kind == Kind::select ? -1 : 0;
      if (!height) height = node.kind == Kind::scroll ? default_scroll_height : node.kind == Kind::text_area ? default_area_height
          : node.kind == Kind::list ? default_list_height : -1;
    }
    return Call().number(methods.size, static_cast<jlong>(handle), static_cast<jint>(width), static_cast<jint>(height));
  }
  void add(std::int64_t handle, Node node) {
    text_bytes += node.text.size();
    const auto window = node.window;
    const auto kind = node.kind;
    nodes.emplace(handle, std::move(node));
    std::lock_guard<std::mutex> lock(routes_mutex);
    routes()[handle] = {inbox, window, kind, false};
  }
  // Menus have no views. The activity gets a description of them whenever one
  // changed: "kind, handle, enabled, modifiers, key, label" for each entry.
  bool item_enabled(const Node &node) {
    const auto *menu = find(node.parent);
    return property(node, "sensitive") && (!menu || menu->kind != Kind::menu || property(*menu, "sensitive"));
  }
  Result sync_menus(std::int64_t handle) {
    auto &window = nodes.at(handle);
    if (!window.menus_changed) return success();
    std::string description;
    const auto line = [&](std::int64_t id, const Node &node) {
      const auto shortcut = parse_shortcut(node.shortcut).value_or(Shortcut{});
      for (const auto number : {static_cast<std::int64_t>(node.kind), id, std::int64_t(item_enabled(node)),
               std::int64_t(shortcut.control | shortcut.shift << 1 | shortcut.alt << 2), std::int64_t(shortcut.key)})
        description += std::to_string(number) + '\t';
      description += node.text + '\n';
    };
    for (const auto &[menu_id, menu] : nodes) {
      if (menu.kind != Kind::menu || menu.window != handle) continue;
      line(menu_id, menu);
      for (const auto &[id, node] : nodes) if (node.parent == menu_id) line(id, node);
    }
    Call call;
    auto result = call.number(methods.menus, static_cast<jlong>(handle), call.bytes(description));
    if (result) window.menus_changed = false;
    return result;
  }
  static bool dialog_open(std::int64_t dialog) {
    std::lock_guard<std::mutex> lock(routes_mutex);
    const auto found = routes().find(dialog);
    return found != routes().end() && found->second.dialog;
  }
  bool has_dialog(std::int64_t window) {
    std::lock_guard<std::mutex> lock(routes_mutex);
    return std::any_of(routes().begin(), routes().end(), [&](const auto &item) {
      return item.second.dialog && item.second.window == window; });
  }
  // Forget the subtree at handle: nodes, routes, queued events and snapshots.
  void forget(std::int64_t handle) {
    // Children always have larger handles than their parent.
    std::set<std::int64_t> removed{handle};
    for (const auto &[id, node] : nodes) if (removed.count(node.parent)) removed.insert(id);
    {
      std::lock_guard<std::mutex> lock(routes_mutex);
      for (auto item = routes().begin(); item != routes().end();)
        item = removed.count(item->first) || removed.count(item->second.window) ? routes().erase(item) : std::next(item);
    }
    for (auto id : removed) {
      const auto &node = nodes.at(id);
      text_bytes -= node.text.size(); image_pixels -= node.image_width * node.image_height;
      nodes.erase(id);
    }
    {
      std::lock_guard<std::mutex> lock(inbox->mutex);
      auto &events = inbox->events;
      for (auto item = events.begin(); item != events.end();) {
        if (!removed.count(item->target) && !removed.count(item->window)) { ++item; continue; }
        inbox->bytes -= item->text.size(); item = events.erase(item);
      }
      inbox->failed.erase(handle);
    }
    for (auto item = snapshots.begin(); item != snapshots.end();) {
      if (!removed.count(item->second.target) && !removed.count(item->second.window)) { ++item; continue; }
      snapshot_bytes -= item->second.text.size(); item = snapshots.erase(item);
    }
  }
  void dispose() noexcept {
    try {
      std::vector<std::int64_t> windows;
      for (const auto &[id, node] : nodes) if (node.kind == Kind::window) windows.push_back(id);
      for (auto id : windows) { Call().number(methods.remove, static_cast<jlong>(id)); forget(id); }
    } catch (...) { /* The process is ending or out of memory; Android reclaims the views. */ }
  }
};

bool available() noexcept { return bridge != nullptr; }
Context::Context() : impl_(std::make_shared<Impl>()) {}
Context::~Context() { if (impl_) impl_->dispose(); }
void Context::clear() noexcept {
  if (!impl_) return;
  impl_->dispose();
  try { impl_ = std::make_shared<Impl>(); } catch (...) { impl_.reset(); }
}

#define NIL_UI_CHECK() \
  if (!impl_) return failure("context allocation failed"); \
  if (auto checked = impl_->check(); !checked) return checked

Result Context::window(const std::string &title, std::int64_t width, std::int64_t height) {
  NIL_UI_CHECK();
  if (!valid_text(title)) return failure(text_error);
  if (width < 1 || width > 16384 || height < 1 || height > 16384)
    return failure("window width and height must be between 1 and 16384");
  if (!available()) return failure("windows require an Android application; this process has no activity");
  if (title.size() > max_event_text_bytes - impl_->text_bytes) return failure("stored text limit exceeded (16 MiB per context)");
  if (impl_->nodes.size() >= max_widgets || static_cast<std::size_t>(std::count_if(impl_->nodes.begin(), impl_->nodes.end(),
        [](const auto &item) { return item.second.kind == Kind::window; })) >= max_windows)
    return failure("window or widget limit exceeded (64 windows, 4096 widgets per context)");
  const auto handle = fresh_handle();
  if (!handle) return failure("handle space exhausted");
  Call call;
  if (auto result = call.number(methods.window, static_cast<jlong>(handle), call.bytes(title)); !result) return result;
  Impl::Node node{Kind::window, 0, handle, title, {{"width", width}, {"height", height}, {"visible", 0}, {"sensitive", 1}}, {}, 0, 0, 0, {}, {}, false, false};
  impl_->add(handle, std::move(node));
  return success(handle);
}

Result Context::widget(const std::string &kind, std::int64_t parent, const std::string &supplied) {
  NIL_UI_CHECK();
  if (!valid_text(supplied)) return failure(text_error);
  Kind named;
  if (!kind_named(kind, named)) return failure(kind_error);
  const std::string label = named == Kind::text_area || has_items(named) ? normalize_lines(supplied) : supplied;
  if (label.size() > max_event_text_bytes - impl_->text_bytes) return failure("stored text limit exceeded (16 MiB per context)");
  if (auto result = check_content(named, label); !result) return result;
  auto *owner = impl_->find(parent);
  if (!owner) return Impl::bad_handle();
  if (auto result = check_parent(named, owner->kind); !result) return result;
  if (impl_->nodes.size() >= max_widgets) return failure("widget limit exceeded (4096 per context)");
  // Android measures and draws nested views recursively on a fixed stack.
  if (owner->depth >= max_depth) return failure("widgets nest at most 64 levels deep on Android");
  Impl::Node node{named, parent, owner->window, label, {{"visible", 1}, {"sensitive", 1}}, {}, owner->depth + 1, 0, 0, {}, {},
                  named == Kind::separator && owner->kind == Kind::menu, false};
  if (node.menu()) {
    const auto handle = fresh_handle();
    if (!handle) return failure("handle space exhausted");
    impl_->nodes.at(node.window).menus_changed = true;
    impl_->add(handle, std::move(node));
    return success(handle);
  }
  if (owner->kind == Kind::grid) {
    // The first free cell in column zero, as on the desktop providers.
    std::vector<std::pair<std::int64_t, std::int64_t>> occupied;
    for (const auto &[id, sibling] : impl_->nodes)
      if (sibling.parent == parent && sibling.placement.column == 0)
        occupied.emplace_back(sibling.placement.row, sibling.placement.row + sibling.placement.rows);
    std::sort(occupied.begin(), occupied.end());
    for (const auto &[start, end] : occupied) {
      if (node.placement.row < start) break;
      node.placement.row = std::max(node.placement.row, end);
    }
    if (node.placement.row > 65535) return failure("grid row limit exceeded");
  }
  const auto handle = fresh_handle();
  if (!handle) return failure("handle space exhausted");
  Call call;
  const auto enabled = static_cast<jboolean>(impl_->effective(owner, "sensitive"));
  if (auto result = call.number(methods.widget, static_cast<jlong>(handle), static_cast<jint>(node.kind),
        static_cast<jlong>(parent), call.bytes(label), enabled, static_cast<jint>(node.placement.row)); !result) return result;
  const bool sized = accepts_size_request(node.kind);
  impl_->add(handle, std::move(node));
  if (sized)
    if (auto result = Impl::request_size(handle, impl_->nodes.at(handle)); !result) {
      destroy_widget(handle);
      return result;
    }
  return success(handle);
}

Result Context::grid_attach(std::int64_t grid, std::int64_t child, std::int64_t column,
                            std::int64_t row, std::int64_t column_span, std::int64_t row_span) {
  NIL_UI_CHECK();
  auto *parent = impl_->find(grid); auto *node = impl_->find(child);
  if (!parent || !node) return Impl::bad_handle();
  if (parent->kind != Kind::grid || node->parent != grid)
    return failure("grid_attach requires a child of the specified grid");
  if (column < 0 || row < 0 || column_span < 1 || row_span < 1 ||
      column > 65535 || row > 65535 || column_span > 65536 - column || row_span > 65536 - row)
    return failure("grid coordinates and spans must fit within 0..65535");
  const Placement placement{column, row, column_span, row_span};
  for (const auto &[id, other] : impl_->nodes)
    if (id != child && other.parent == grid && overlaps(placement, other.placement))
      return failure("grid placement overlaps an existing child");
  if (auto result = Call().number(methods.place, static_cast<jlong>(child), static_cast<jint>(column), static_cast<jint>(row),
        static_cast<jint>(column_span), static_cast<jint>(row_span)); !result) return result;
  node->placement = placement;
  return success();
}

Result Context::set_text(std::int64_t handle, const std::string &supplied) {
  NIL_UI_CHECK();
  if (!valid_text(supplied)) return failure(text_error);
  auto *node = impl_->find(handle); if (!node) return Impl::bad_handle();
  const std::string text = node->kind == Kind::text_area || has_items(node->kind) ? normalize_lines(supplied) : supplied;
  if (container(node->kind) && node->kind != Kind::window) return failure("container does not have a text property");
  if (auto result = check_content(node->kind, text); !result) return result;
  if (text.size() > max_event_text_bytes - (impl_->text_bytes - node->text.size())) return failure("stored text limit exceeded (16 MiB per context)");
  if (node->menu()) impl_->nodes.at(node->window).menus_changed = true;
  else {
    Call call;
    if (auto result = call.number(has_items(node->kind) ? methods.items : methods.text, static_cast<jlong>(handle), call.bytes(text)); !result) return result;
  }
  impl_->text_bytes = impl_->text_bytes - node->text.size() + text.size();
  node->text = text;
  return success();
}

Result Context::read_text(std::int64_t handle) {
  NIL_UI_CHECK();
  auto *node = impl_->find(handle); if (!node) return Impl::bad_handle();
  if (container(node->kind) && node->kind != Kind::window) return failure("container does not have a text property");
  if (!text_entry(node->kind) && node->kind != Kind::text_area) return {0, node->text, {}};
  auto result = Call().text(methods.read_text, handle);
  if (result && node->kind == Kind::text_area) result.text = normalize_lines(result.text);
  if (result && !valid_text(result.text)) return failure(text_error);
  return result;
}

Result Context::set_image(std::int64_t handle, const std::string &path) {
  NIL_UI_CHECK();
  auto *node = impl_->find(handle); if (!node) return Impl::bad_handle();
  if (node->kind != Kind::image) return failure("set_image requires an image");
  ImageFile file;
  try { if (auto result = read_image(path, file); !result) return result; }
  catch (...) { return failure("image allocation failed"); }
  const auto retained = impl_->image_pixels - node->image_width * node->image_height;
  if (file.width * file.height > max_context_image_pixels - retained) return failure(image_budget_error);
  {
    Call call;
    const auto result = call.number(methods.image, static_cast<jlong>(handle), call.bytes(file.bytes),
                                    static_cast<jint>(file.width), static_cast<jint>(file.height));
    if (!result) return result;
    if (!result.number) return failure("image file could not be decoded");
  }
  node->image_width = file.width; node->image_height = file.height;
  impl_->image_pixels = retained + file.width * file.height;
  if (auto result = Impl::request_size(handle, *node); !result) return result;
  return success();
}

Result Context::set_number(std::int64_t handle, const std::string &property, std::int64_t value) {
  NIL_UI_CHECK();
  auto *node = impl_->find(handle); if (!node) return Impl::bad_handle();
  const auto send = [&](std::int64_t target, const char *name, std::int64_t number) {
    return Call().number(methods.number, static_cast<jlong>(target), code(name), static_cast<jint>(number));
  };
  if (node->menu()) {
    if (value != 0 && value != 1) return failure("flag properties require exactly 0 or 1");
    if (property == "checked" && node->kind == Kind::menu_check) { // The activity changes it too, so it keeps the state.
      if (auto result = impl_->sync_menus(node->window); !result) return result;
      const auto result = send(handle, "checked", value);
      return result ? success() : result;
    }
    if (property != "sensitive") return failure(property == "checked" ? checked_error : menu_property_error);
    node->properties[property] = value;
    impl_->nodes.at(node->window).menus_changed = true;
    return success();
  }
  if (property == "selected") {
    if (!has_items(node->kind)) return failure(selection_error);
    if (value < (node->kind == Kind::list ? -1 : 0) || value >= count_items(node->text)) return failure("selected is outside the items");
    const auto result = send(handle, "selected", value);
    return result ? success() : result;
  }
  if (range_property(property)) {
    if (!has_range(node->kind)) return failure(range_error);
    auto range = node->range;
    if (node->kind == Kind::slider) { // The user may have moved it.
      const auto current = Call().number(methods.read, static_cast<jlong>(handle), code("value"));
      if (!current) return current;
      range.value = current.number;
    }
    if (auto result = change_range(range, property, value); !result) return result;
    if (auto result = Call().number(methods.range, static_cast<jlong>(handle), static_cast<jint>(range.minimum),
          static_cast<jint>(range.maximum), static_cast<jint>(range.value)); !result) return result;
    node->range = range;
    return success();
  }
  if (property == "focus") {
    if (value != 1) return failure("focus accepts only 1 to request keyboard focus");
    if (container(node->kind) || node->kind == Kind::image || node->kind == Kind::progress || node->kind == Kind::separator)
      return failure("widget cannot receive keyboard focus");
    const auto result = send(handle, "focus", 1);
    if (!result) return result;
    return result.number ? success() : failure("widget cannot receive keyboard focus");
  }
  const bool flag = property == "visible" || property == "sensitive" || property == "hexpand" || property == "vexpand" || property == "checked";
  const bool margin = property == "margin" || property == "margin_start" || property == "margin_end" || property == "margin_top" || property == "margin_bottom";
  const bool size = property == "width" || property == "height";
  const bool request = property == "request_width" || property == "request_height";
  if (!flag && !margin && !size && !request && property != "spacing" && property != "scroll_y")
    return failure("unknown or read-only numeric property");
  if (request) {
    if (!accepts_size_request(node->kind)) return failure(request_error);
    if (value < 0 || value > 16384) return failure("requested width and height must be between 0 and 16384");
    node->properties[property] = value;
    const auto result = Impl::request_size(handle, *node);
    return result ? success() : result;
  }
  if (property == "scroll_y") {
    if (node->kind != Kind::scroll) return failure(scroll_error);
    if (value < 0 || value > std::numeric_limits<std::int32_t>::max()) return failure("scroll position must be between 0 and 2147483647");
    const auto result = send(handle, "scroll_y", value);
    return result ? success() : result;
  }
  if (flag && value != 0 && value != 1) return failure("flag properties require exactly 0 or 1");
  if ((margin || property == "spacing") && (value < 0 || value > 4096)) return failure("margins and spacing must be between 0 and 4096");
  if (size && (node->kind != Kind::window || value < 1 || value > 16384)) return failure("width and height are window properties between 1 and 16384");
  if (property == "checked" && !has_checked(node->kind)) return failure(checked_error);
  if (property == "checked" && node->kind == Kind::radio && !value) return failure("choose another radio button to clear this one");
  if (property == "spacing" && !container(node->kind)) return failure(spacing_error);

  if (property == "margin") {
    for (const auto *side : {"margin_start", "margin_end", "margin_top", "margin_bottom"}) {
      if (auto result = send(handle, side, value); !result) return result;
      node->properties[side] = value;
    }
    return success();
  }
  if (property == "sensitive") {
    // Android does not disable the children of a disabled view.
    node->properties[property] = value;
    std::set<std::int64_t> subtree{handle};
    for (const auto &[id, child] : impl_->nodes) {
      if (id != handle && !subtree.count(child.parent)) continue;
      subtree.insert(id);
      if (container(child.kind) || child.menu()) continue;
      if (auto result = send(id, "sensitive", impl_->effective(&child, "sensitive")); !result) return result;
    }
    return success();
  }
  if (property == "visible" && node->kind == Kind::window)
    if (auto result = impl_->sync_menus(handle); !result) return result;
  // An Android window fills the space the system gives it; the requested size
  // is kept for reading back until the window has a real one.
  if (!size)
    if (auto result = send(handle, property.c_str(), value); !result) return result;
  if (property != "checked") node->properties[property] = value;
  return success();
}

Result Context::read_number(std::int64_t handle, const std::string &property) {
  NIL_UI_CHECK();
  auto *node = impl_->find(handle); if (!node) return Impl::bad_handle();
  const auto read = [&] { return Call().number(methods.read, static_cast<jlong>(handle), code(property)); };
  if (property == "kind") return success(static_cast<std::int64_t>(node->kind));
  if (property == "parent") return success(node->parent);
  if (node->menu()) {
    if (property == "sensitive") return success(Impl::property(*node, "sensitive"));
    if (property == "effective_sensitive") return success(impl_->item_enabled(*node));
    if (property != "checked" || node->kind != Kind::menu_check) return failure(property == "checked" ? checked_error : menu_property_error);
    if (auto result = impl_->sync_menus(node->window); !result) return result;
    return read();
  }
  if (property == "checked") return has_checked(node->kind) ? read() : failure(checked_error);
  if (property == "selected") return has_items(node->kind) ? read() : failure(selection_error);
  if (range_property(property)) {
    if (!has_range(node->kind)) return failure(range_error);
    if (property == "value" && node->kind == Kind::slider) return read();
    return success(property == "minimum" ? node->range.minimum : property == "maximum" ? node->range.maximum : node->range.value);
  }
  if (property == "effective_visible") return success(impl_->effective(node, "visible"));
  if (property == "effective_sensitive") return success(impl_->effective(node, "sensitive"));
  if (property == "focus") return read();
  if (property == "scroll_y" || property == "scroll_max")
    return node->kind == Kind::scroll ? read() : failure(scroll_error);
  if (property == "image_width" || property == "image_height") {
    if (node->kind != Kind::image) return failure("image dimensions require an image");
    return success(property == "image_width" ? node->image_width : node->image_height);
  }
  if (property == "request_width" || property == "request_height")
    return accepts_size_request(node->kind) ? success(Impl::property(*node, property)) : failure(request_error);
  if (property == "width" || property == "height") {
    const auto result = read(); // -1 before the first layout.
    if (!result || result.number >= 0) return result;
    return success(node->kind == Kind::window ? Impl::property(*node, property) : 0);
  }
  if (property == "spacing" && !container(node->kind)) return failure(spacing_error);
  if (property == "margin") {
    const auto start = Impl::property(*node, "margin_start");
    for (const auto *side : {"margin_end", "margin_top", "margin_bottom"})
      if (Impl::property(*node, side) != start) return failure("margins differ; read each margin side separately");
    return success(start);
  }
  if (!property_codes.count(property)) return failure("unknown numeric property");
  return success(Impl::property(*node, property));
}

Result Context::set_string(std::int64_t handle, const std::string &property, const std::string &text) {
  NIL_UI_CHECK();
  if (!valid_text(text)) return failure(text_error);
  auto *node = impl_->find(handle); if (!node) return Impl::bad_handle();
  if (node->in_menu) return failure(menu_property_error);
  if (auto result = check_string(node->kind, property, text); !result) return result;
  if (property == "shortcut") {
    for (const auto &[id, other] : impl_->nodes)
      if (!text.empty() && id != handle && other.window == node->window && other.shortcut == text) return failure(shortcut_used_error);
    node->shortcut = text;
    impl_->nodes.at(node->window).menus_changed = true;
    return success();
  }
  Call call;
  return call.number(methods.hint, static_cast<jlong>(handle), static_cast<jboolean>(property == "placeholder"), call.bytes(text));
}

Result Context::dialog(std::int64_t window, const std::string &kind, const std::string &title, const std::string &detail) {
  NIL_UI_CHECK();
  auto *node = impl_->find(window); if (!node) return Impl::bad_handle();
  DialogRequest request;
  if (auto result = check_dialog(kind, title, detail, request); !result) return result;
  if (node->kind != Kind::window || !Impl::property(*node, "visible") || impl_->has_dialog(window)) return failure(dialog_window_error);
  const auto handle = fresh_handle(); if (!handle) return failure("handle space exhausted");
  std::string extensions;
  for (const auto &extension : request.extensions) extensions += (extensions.empty() ? "" : ",") + extension;
  {
    std::lock_guard<std::mutex> lock(routes_mutex);
    routes()[handle] = {impl_->inbox, window, Kind::window, true};
  }
  Call call;
  if (auto result = call.number(methods.dialog, static_cast<jlong>(handle), static_cast<jlong>(window), static_cast<jint>(request.kind),
        call.bytes(title), call.bytes(detail), call.bytes(extensions)); !result) {
    std::lock_guard<std::mutex> lock(routes_mutex);
    routes().erase(handle);
    return result;
  }
  return success(handle);
}
Result Context::dismiss_dialog(std::int64_t dialog) {
  NIL_UI_CHECK();
  if (!Impl::dialog_open(dialog)) return failure(dialog_handle_error);
  return Call().number(methods.dismiss, static_cast<jlong>(dialog));
}
Result Context::set_clipboard(std::int64_t window, const std::string &text) {
  NIL_UI_CHECK();
  if (!valid_text(text)) return failure(text_error);
  auto *node = impl_->find(window); if (!node) return Impl::bad_handle();
  if (node->kind != Kind::window) return failure("the clipboard requires a window");
  Call call;
  return call.number(methods.copy, call.bytes(text));
}
Result Context::request_clipboard(std::int64_t window) {
  NIL_UI_CHECK();
  auto *node = impl_->find(window); if (!node) return Impl::bad_handle();
  if (node->kind != Kind::window) return failure("the clipboard requires a window");
  return Call().number(methods.paste, static_cast<jlong>(window));
}
Result Context::open_link(std::int64_t window, const std::string &address) {
  NIL_UI_CHECK();
  auto *node = impl_->find(window); if (!node) return Impl::bad_handle();
  if (node->kind != Kind::window) return failure("opening a link requires a window");
  if (auto result = check_link(address); !result) return result;
  Call call;
  const auto result = call.number(methods.link, call.bytes(address));
  if (!result) return result;
  return result.number ? success() : failure("no application can open the link");
}

Result Context::activate(std::int64_t handle) {
  NIL_UI_CHECK();
  auto *node = impl_->find(handle); if (!node) return Impl::bad_handle();
  if (!activatable(node->kind)) return failure(activate_error);
  if (node->menu())
    if (auto result = impl_->sync_menus(node->window); !result) return result;
  if (node->menu() ? !impl_->item_enabled(*node) : !impl_->effective(node, "sensitive")) return failure("cannot activate an insensitive widget or a child of an insensitive container");
  const auto result = Call().number(methods.activate, static_cast<jlong>(handle));
  if (!result) return result;
  return result.number ? success() : failure("Android could not activate the widget");
}

Result Context::poll(std::int64_t window) {
  NIL_UI_CHECK();
  auto *node = impl_->find(window); if (!node) return Impl::bad_handle();
  if (node->kind != Kind::window) return failure("poll requires a window");
  if (auto result = impl_->sync_menus(window); !result) return result;
  auto &inbox = *impl_->inbox;
  std::lock_guard<std::mutex> lock(inbox.mutex);
  if (inbox.failed.erase(window))
    return failure("event queue limit or allocation exceeded; one or more events were lost");
  const auto found = std::find_if(inbox.events.begin(), inbox.events.end(),
                                  [window](const auto &event) { return event.window == window; });
  if (found == inbox.events.end()) return success(0);
  if (impl_->snapshots.size() >= max_snapshots || found->text.size() > max_event_text_bytes - impl_->snapshot_bytes)
    return failure("event snapshot limit exceeded; release previously returned snapshots");
  const auto handle = fresh_handle(); if (!handle) return failure("handle space exhausted");
  impl_->snapshots.emplace(handle, *found);
  impl_->snapshot_bytes += found->text.size(); inbox.bytes -= found->text.size();
  inbox.events.erase(found);
  return success(handle);
}

Result Context::event_number(std::int64_t snapshot, const std::string &field) {
  NIL_UI_CHECK();
  const auto found = impl_->snapshots.find(snapshot);
  if (found == impl_->snapshots.end()) return failure("unknown, released, or foreign event snapshot");
  const auto &event = found->second;
  if (field == "kind") return success(event.kind);
  if (field == "target") return success(event.target);
  if (field == "window") return success(event.window);
  if (field == "checked") return success(event.checked);
  if (field == "value") return success(event.value);
  return failure("event field must be kind, target, window, checked, or value");
}

Result Context::event_text(std::int64_t snapshot) {
  NIL_UI_CHECK();
  const auto found = impl_->snapshots.find(snapshot);
  if (found == impl_->snapshots.end()) return failure("unknown, released, or foreign event snapshot");
  return {0, found->second.text, {}};
}

Result Context::release_event(std::int64_t snapshot) {
  NIL_UI_CHECK();
  const auto found = impl_->snapshots.find(snapshot);
  if (found == impl_->snapshots.end()) return failure("unknown, released, or foreign event snapshot");
  impl_->snapshot_bytes -= found->second.text.size(); impl_->snapshots.erase(found);
  return success();
}

Result Context::destroy_widget(std::int64_t handle) {
  NIL_UI_CHECK();
  auto *node = impl_->find(handle); if (!node) return Impl::bad_handle();
  if (node->kind == Kind::window)
    return failure("destroy_widget requires a non-window widget; use close for windows");
  if (node->menu()) impl_->nodes.at(node->window).menus_changed = true;
  else if (auto result = Call().number(methods.remove, static_cast<jlong>(handle)); !result) return result;
  impl_->forget(handle);
  return success();
}

Result Context::close(std::int64_t window) {
  NIL_UI_CHECK();
  auto *node = impl_->find(window); if (!node) return Impl::bad_handle();
  if (node->kind != Kind::window) return failure("close requires a window");
  if (auto result = Call().number(methods.remove, static_cast<jlong>(window)); !result) return result;
  impl_->forget(window);
  return success();
}
} // namespace ny::ui
