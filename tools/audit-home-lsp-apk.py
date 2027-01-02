from pathlib import Path
import sys,zipfile,json,hashlib
N=Path(__file__).resolve().parents[1]/'app/src/main/java/io/github/offlineglass/hook/adapters/mi_home/native';sys.path.insert(0,str(N));from resolve_contract import Elf
p=Path(sys.argv[1]);prefix='assets/mi_home_inprocess/'
with zipfile.ZipFile(p)as z:
 m=json.loads(z.read(prefix+'manifest.json'));assert m['backend']=='lsp-in-process'and len(m['files'])==10
 names={x['name']for x in m['files']};assert all(n.startswith('lib')and n.endswith('.so')for n in names)
 exports={}
 for r in m['files']:
  d=z.read(prefix+r['name']);assert hashlib.sha256(d).hexdigest()==r['sha256'];e=Elf(d);exports[r['name']]={n for n,_,_,_ in e.symbols()}
  native_entry='lib/arm64-v8a/'+r['name']
  assert z.read(native_entry)==d, 'Native entry payload differs from immutable manifest'
  assert z.getinfo(native_entry).compress_type==zipfile.ZIP_STORED, 'Native sibling cannot load from APK'
  if r['name']!='libliquidtab_home_runtime.so':
   assert 'mi_home_bridge_prepare' in exports[r['name']], 'Explicit initialization ABI missing'
   assert b'mi_home_allocate_relay\0'in d,'Component bypasses shared target-private relay allocator'
  else:
   for api in [b'content_resolver_operation_call\0',b'Bundle_get_spibinder\0',b'io.github.offlineglass.home.Settings\0',b'io.github.offlineglass.home.SettingsCallback\0']:
    assert api in d,'Module-owned native Binder settings capability missing: '+repr(api)
   assert b'io.github.offlineglass.home.%u'not in d,'Retired SELinux-blocked Unix settings transport remains'
  assert b'/data/local/tmp/liquidtab-home-probe/'not in d, r['name']+' retains fixed runtime root'
  assert b'ptrace\0'not in d and b'execve\0'not in d and b'popen\0'not in d,r['name']+' has external injection dependency'
 for n,symbols in exports.items():
  if n!='libliquidtab_home_runtime.so':assert {'mi_home_bridge_set_enabled','mi_home_bridge_status','mi_home_bridge_target'}<=symbols
 assert {'mi_home_owned_menu_storage'}<=exports['libliquidtab_home_folder_interactions_v6.so']
 assert {'mi_home_bind_semantics_owner','mi_home_visit_legacy_model','mi_home_owned_semantics_relay'}<=exports['libliquidtab_home_semantic_provider.so']
 # The input hooks must subscribe to the same decoded window graph. A stale
 # provider/consumer pair can still pass the individual bridge export tests.
 semantic_api={'mi_home_refresh_semantic_snapshot','mi_home_refresh_interaction_graph','mi_home_semantic_packets'}
 assert semantic_api<=exports['libliquidtab_home_semantic_provider.so']
 consumer=z.read(prefix+'libliquidtab_home_folder_interactions_v6.so')
 assert all(name.encode()+b'\0' in consumer for name in semantic_api)
 assert b'mi_home_visit_legacy_model\0' not in consumer,'Interaction bridge still seeds a duplicate graph'
 assert 'mi_home_set_binding_observer'in exports['libliquidtab_home_semantic_provider.so'],'Actual semantic producer lacks lifecycle rebind ABI'
 assert {'mi_home_set_surface_policy','mi_home_flush_settings','mi_home_dock_quadrant','mi_home_surface_events'} <= exports['libliquidtab_home_kyant_v163.so']
 assert {'mi_home_dock_baseline','mi_home_dock_icons','mi_home_dock_density'} <= exports['libliquidtab_home_dock_layout_v16.so']
 assert {'mi_home_native_blur_capable','mi_home_native_radius_capable'} <= exports['libliquidtab_home_runtime.so']
 assert 'mi_home_layout_diagnostic'in exports['libliquidtab_home_dock_layout_v16.so']
 assert {'mi_home_set_dock_height','mi_home_observe_dock_paint'}<=exports['libliquidtab_home_dock_layout_v16.so'],'Dock height/actual-paint alignment ABI missing'
 assert 'mi_home_set_dock_geometry' in exports['libliquidtab_home_dock_layout_v16.so'],'Atomic Dock settings ABI missing'
 assert 'mi_home_dock_height_contract'in exports['libliquidtab_home_runtime.so'],'Current-app semantic height binding missing'
 assert 'mi_home_dock_height_error'in exports['libliquidtab_home_runtime.so'],'Height binding rejection reason missing'
 assert {'mi_home_resolve_dock_layout','mi_home_resolve_dock_refresh','mi_home_resolve_menu_scene',
         'mi_home_resolve_menu_panel','mi_home_resolve_material_roles','mi_home_resolve_folder_sites'}<=exports['libliquidtab_home_runtime.so']
 assert 'com.miui.home' in z.read('assets/liquidtab_hyperos_scope').decode().splitlines()
 assert 'staticScope=false' in z.read('META-INF/xposed/module.prop').decode().splitlines()
 for scope in ['assets/xposed_scope','META-INF/xposed/scope.list']:assert 'com.miui.home' not in z.read(scope).decode().splitlines()
 for method in ['ready','apply','refresh']:assert any(n.endswith('HomeNativeRuntime_'+method)for n in exports['libliquidtab_home_runtime.so'])
 assert z.read('META-INF/xposed/native_init.list').decode().strip()=='libliquidtab_home_runtime.so'
 assert 'native_init' in exports['libliquidtab_home_runtime.so']
 assert {'mi_home_engine_offset','mi_home_engine_compare','mi_home_engine_patch_allowed'}<=exports['libliquidtab_home_runtime.so']
 assert 'mi_home_allocate_relay'in exports['libliquidtab_home_runtime.so']
 assert {'mi_home_core_guard_prepare','mi_home_guard_protect_target','mi_home_guard_protect_dock',
         'mi_home_resolve_semantics_site'}<=exports['libliquidtab_home_runtime.so']
 assert 'mi_home_resolve_capture_contract' not in exports['libliquidtab_home_runtime.so']
 assert 'mi_home_widget_floating_counts' in exports['libliquidtab_home_material_roles_v59.so']
 assert 'mi_home_widget_capture_contours' in exports['libliquidtab_home_kyant_v163.so']
 assert 'mi_home_widget_path_status' in exports['libliquidtab_home_kyant_v163.so']
 assert 'mi_home_widget_canvas_clips' in exports['libliquidtab_home_runtime.so']
 assert 'mi_home_widget_clip_role' in exports['libliquidtab_home_material_roles_v59.so']
print('PASS LSP native entry,10 APK-owned payloads,shared semantic engine binding and no fixed-root/ptrace/exec activation dependency')
