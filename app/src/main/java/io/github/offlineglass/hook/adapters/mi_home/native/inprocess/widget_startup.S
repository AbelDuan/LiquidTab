// Preserve the managed frame and arguments at the layout inflation entry.
.text
.global mi_home_widget_startup_hook
.hidden mi_home_widget_startup_hook
.hidden mi_home_widget_startup_pending
.hidden mi_home_widget_startup_original
.hidden mi_home_await_widget_startup
.type mi_home_widget_startup_hook,%function
mi_home_widget_startup_hook:
 adrp x16,mi_home_widget_startup_pending
 add x16,x16,:lo12:mi_home_widget_startup_pending
 ldar w16,[x16]
 cbz w16,1f
 sub sp,sp,#672
 .irp r,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15
 str x\r,[sp,#(8*\r)]
 .endr
 stp x18,x30,[sp,#128]
 mrs x16,nzcv
 str x16,[sp,#144]
 .irp r,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31
 str q\r,[sp,#(160+16*\r)]
 .endr
 bl mi_home_await_widget_startup
 .irp r,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31
 ldr q\r,[sp,#(160+16*\r)]
 .endr
 ldr x16,[sp,#144]
 msr nzcv,x16
 ldp x18,x30,[sp,#128]
 .irp r,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15
 ldr x\r,[sp,#(8*\r)]
 .endr
 add sp,sp,#672
1:
 adrp x16,mi_home_widget_startup_original
 ldr x16,[x16,:lo12:mi_home_widget_startup_original]
 br x16
.size mi_home_widget_startup_hook,.-mi_home_widget_startup_hook

// Folder grid sites use a 16-byte entry per role. x17 was saved by the relay.
.text
.balign 16
.global mi_home_folder_entries
.hidden mi_home_folder_entries
.hidden mi_home_folder_dispatch
.type mi_home_folder_entries,%function
mi_home_folder_entries:
 .irp role,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31,32,33,34,35,36,37,38,39,40,41,42,43,44,45,46,47,48,49,50,51,52,53,54,55,56,57,58,59,60,61,62,63,64,65,66,67,68,69,70,71,72,73,74,75,76,77,78,79,80
 hint #36
 mov x17,#\role
 b .Lfolder_common
 nop
 .endr
.Lfolder_common:
 sub sp,sp,#768
 .irp r,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30
 str x\r,[sp,#(8*\r)]
 .endr
 mrs x16,nzcv
 str x16,[sp,#248]
 .irp r,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31
 str q\r,[sp,#(256+16*\r)]
 .endr
 mov x0,sp
 bl mi_home_folder_dispatch
 mov x17,x0
 .irp r,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31
 ldr q\r,[sp,#(256+16*\r)]
 .endr
 ldr x16,[sp,#248]
 msr nzcv,x16
 .irp r,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,18,19,20,21,22,23,24,25,26,27,28,29,30
 ldr x\r,[sp,#(8*\r)]
 .endr
 add sp,sp,#768
 br x17
.size mi_home_folder_entries,.-mi_home_folder_entries
