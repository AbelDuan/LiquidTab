.text
.global gallery_save_layer_hook
.hidden gallery_save_layer_hook
.hidden gallery_save_layer_original
.type gallery_save_layer_hook, %function
gallery_save_layer_hook:
    sub sp, sp, #224
    stp x0, x1, [sp, #0]
    stp x2, x3, [sp, #16]
    stp x4, x5, [sp, #32]
    stp x6, x7, [sp, #48]
    stp x8, x30, [sp, #64]
    stp q0, q1, [sp, #80]
    stp q2, q3, [sp, #112]
    stp q4, q5, [sp, #144]
    stp q6, q7, [sp, #176]
    mov x9, x1
    mov x1, x3
    mov x3, x9
    bl gallery_select_layer
    mov x9, x0
    mov x10, x1
    ldp x0, x1, [sp, #0]
    ldp x2, x3, [sp, #16]
    mov x3, x9
    mov x2, x10
    ldp x4, x5, [sp, #32]
    ldp x6, x7, [sp, #48]
    ldp x8, x30, [sp, #64]
    ldp q0, q1, [sp, #80]
    ldp q2, q3, [sp, #112]
    ldp q4, q5, [sp, #144]
    ldp q6, q7, [sp, #176]
    add sp, sp, #224
    adrp x17, :got:gallery_save_layer_original
    ldr x17, [x17, :got_lo12:gallery_save_layer_original]
    ldr x17, [x17]
    br x17
.size gallery_save_layer_hook, .-gallery_save_layer_hook
.section .note.GNU-stack,"",%progbits
