/* The parts of the Khronos OpenMAX IL 1.1.2 headers (OMX_Types.h, OMX_Core.h, OMX_Component.h, OMX_Index.h, OMX_IVCommon.h,
 * OMX_Video.h) that a video decoder component needs, with Android's values for the codings it added (VP8, VP9, HEVC).
 * Written for OneAEmu, 2026-12-17, from the published specification; layouts are the natural-alignment ones Android builds
 * the headers with (no packing), so OMX_TICKS (a 64-bit integer on Android) sits 8-byte aligned in the buffer header. */
#pragma once
#include <stddef.h>
#include <stdint.h>

typedef uint8_t OMX_U8;
typedef int8_t OMX_S8;
typedef uint16_t OMX_U16;
typedef uint32_t OMX_U32;
typedef int32_t OMX_S32;
typedef int64_t OMX_S64;
typedef int64_t OMX_TICKS;
typedef void *OMX_PTR;
typedef char *OMX_STRING;
typedef void *OMX_HANDLETYPE;
typedef enum { OMX_FALSE = 0, OMX_TRUE = 1, OMX_BOOL_MAX = 0x7FFFFFFF } OMX_BOOL;
typedef OMX_U32 OMX_INDEXTYPE;     /* an enum in the headers: 4 bytes either way */
typedef OMX_U32 OMX_ERRORTYPE;
typedef OMX_U32 OMX_COMMANDTYPE;
typedef OMX_U32 OMX_STATETYPE;
typedef OMX_U32 OMX_EVENTTYPE;
typedef OMX_U8 OMX_UUIDTYPE[128];

typedef union {
    struct { OMX_U8 nVersionMajor, nVersionMinor, nRevision, nStep; } s;
    OMX_U32 nVersion;
} OMX_VERSIONTYPE;

#define OMX_ALL 0xFFFFFFFFu

/* OMX_ERRORTYPE */
#define OMX_ErrorNone 0u
#define OMX_ErrorInsufficientResources 0x80001000u
#define OMX_ErrorUndefined 0x80001001u
#define OMX_ErrorInvalidComponentName 0x80001002u
#define OMX_ErrorComponentNotFound 0x80001003u
#define OMX_ErrorBadParameter 0x80001005u
#define OMX_ErrorNotImplemented 0x80001006u
#define OMX_ErrorInvalidState 0x8000100Au
#define OMX_ErrorNoMore 0x8000100Eu
#define OMX_ErrorSameState 0x80001012u
#define OMX_ErrorIncorrectStateTransition 0x80001017u
#define OMX_ErrorIncorrectStateOperation 0x80001018u
#define OMX_ErrorUnsupportedSetting 0x80001019u
#define OMX_ErrorUnsupportedIndex 0x8000101Au
#define OMX_ErrorBadPortIndex 0x8000101Bu

/* OMX_COMMANDTYPE */
#define OMX_CommandStateSet 0u
#define OMX_CommandFlush 1u
#define OMX_CommandPortDisable 2u
#define OMX_CommandPortEnable 3u
#define OMX_CommandMarkBuffer 4u

/* OMX_STATETYPE */
#define OMX_StateInvalid 0u
#define OMX_StateLoaded 1u
#define OMX_StateIdle 2u
#define OMX_StateExecuting 3u
#define OMX_StatePause 4u
#define OMX_StateWaitForResources 5u

/* OMX_EVENTTYPE */
#define OMX_EventCmdComplete 0u
#define OMX_EventError 1u
#define OMX_EventMark 2u
#define OMX_EventPortSettingsChanged 3u
#define OMX_EventBufferFlag 4u

/* buffer flags */
#define OMX_BUFFERFLAG_EOS 0x00000001u
#define OMX_BUFFERFLAG_STARTTIME 0x00000002u
#define OMX_BUFFERFLAG_DECODEONLY 0x00000004u
#define OMX_BUFFERFLAG_DATACORRUPT 0x00000008u
#define OMX_BUFFERFLAG_ENDOFFRAME 0x00000010u
#define OMX_BUFFERFLAG_SYNCFRAME 0x00000020u
#define OMX_BUFFERFLAG_EXTRADATA 0x00000040u
#define OMX_BUFFERFLAG_CODECCONFIG 0x00000080u

/* OMX_INDEXTYPE */
#define OMX_IndexParamAudioInit 0x01000002u
#define OMX_IndexParamImageInit 0x01000003u
#define OMX_IndexParamVideoInit 0x01000004u
#define OMX_IndexParamOtherInit 0x01000005u
#define OMX_IndexParamStandardComponentRole 0x01000017u
#define OMX_IndexParamPortDefinition 0x02000001u
#define OMX_IndexParamVideoPortFormat 0x06000001u
#define OMX_IndexParamVideoProfileLevelQuerySupported 0x0600000Fu
#define OMX_IndexParamVideoProfileLevelCurrent 0x06000010u
#define OMX_IndexConfigCommonOutputCrop 0x0700000Fu

/* OMX_DIRTYPE, OMX_PORTDOMAINTYPE */
#define OMX_DirInput 0u
#define OMX_DirOutput 1u
#define OMX_PortDomainVideo 1u

/* OMX_VIDEO_CODINGTYPE (VP8, VP9 and HEVC are Android's additions) */
#define OMX_VIDEO_CodingUnused 0u
#define OMX_VIDEO_CodingAVC 7u
#define OMX_VIDEO_CodingHEVC 11u

/* OMX_COLOR_FORMATTYPE */
#define OMX_COLOR_FormatUnused 0u
#define OMX_COLOR_FormatYUV420Planar 19u

/* profiles and levels */
#define OMX_VIDEO_AVCProfileBaseline 0x01u
#define OMX_VIDEO_AVCProfileMain 0x02u
#define OMX_VIDEO_AVCProfileHigh 0x08u
#define OMX_VIDEO_AVCLevel51 0x8000u
#define OMX_VIDEO_HEVCProfileMain 0x01u
#define OMX_VIDEO_HEVCMainTierLevel51 0x10000u

typedef struct {
    OMX_U32 nSize;
    OMX_VERSIONTYPE nVersion;
    OMX_U8 *pBuffer;
    OMX_U32 nAllocLen;
    OMX_U32 nFilledLen;
    OMX_U32 nOffset;
    OMX_PTR pAppPrivate;
    OMX_PTR pPlatformPrivate;
    OMX_PTR pInputPortPrivate;
    OMX_PTR pOutputPortPrivate;
    OMX_HANDLETYPE hMarkTargetComponent;
    OMX_PTR pMarkData;
    OMX_U32 nTickCount;
    OMX_TICKS nTimeStamp;
    OMX_U32 nFlags;
    OMX_U32 nOutputPortIndex;
    OMX_U32 nInputPortIndex;
} OMX_BUFFERHEADERTYPE;

typedef struct {
    OMX_ERRORTYPE (*EventHandler)(OMX_HANDLETYPE hComponent, OMX_PTR pAppData, OMX_EVENTTYPE eEvent, OMX_U32 nData1,
                                  OMX_U32 nData2, OMX_PTR pEventData);
    OMX_ERRORTYPE (*EmptyBufferDone)(OMX_HANDLETYPE hComponent, OMX_PTR pAppData, OMX_BUFFERHEADERTYPE *pBuffer);
    OMX_ERRORTYPE (*FillBufferDone)(OMX_HANDLETYPE hComponent, OMX_PTR pAppData, OMX_BUFFERHEADERTYPE *pBuffer);
} OMX_CALLBACKTYPE;

typedef struct OMX_COMPONENTTYPE {
    OMX_U32 nSize;
    OMX_VERSIONTYPE nVersion;
    OMX_PTR pComponentPrivate;
    OMX_PTR pApplicationPrivate;
    OMX_ERRORTYPE (*GetComponentVersion)(OMX_HANDLETYPE, OMX_STRING, OMX_VERSIONTYPE *, OMX_VERSIONTYPE *, OMX_UUIDTYPE *);
    OMX_ERRORTYPE (*SendCommand)(OMX_HANDLETYPE, OMX_COMMANDTYPE, OMX_U32, OMX_PTR);
    OMX_ERRORTYPE (*GetParameter)(OMX_HANDLETYPE, OMX_INDEXTYPE, OMX_PTR);
    OMX_ERRORTYPE (*SetParameter)(OMX_HANDLETYPE, OMX_INDEXTYPE, OMX_PTR);
    OMX_ERRORTYPE (*GetConfig)(OMX_HANDLETYPE, OMX_INDEXTYPE, OMX_PTR);
    OMX_ERRORTYPE (*SetConfig)(OMX_HANDLETYPE, OMX_INDEXTYPE, OMX_PTR);
    OMX_ERRORTYPE (*GetExtensionIndex)(OMX_HANDLETYPE, OMX_STRING, OMX_INDEXTYPE *);
    OMX_ERRORTYPE (*GetState)(OMX_HANDLETYPE, OMX_STATETYPE *);
    OMX_ERRORTYPE (*ComponentTunnelRequest)(OMX_HANDLETYPE, OMX_U32, OMX_HANDLETYPE, OMX_U32, OMX_PTR);
    OMX_ERRORTYPE (*UseBuffer)(OMX_HANDLETYPE, OMX_BUFFERHEADERTYPE **, OMX_U32, OMX_PTR, OMX_U32, OMX_U8 *);
    OMX_ERRORTYPE (*AllocateBuffer)(OMX_HANDLETYPE, OMX_BUFFERHEADERTYPE **, OMX_U32, OMX_PTR, OMX_U32);
    OMX_ERRORTYPE (*FreeBuffer)(OMX_HANDLETYPE, OMX_U32, OMX_BUFFERHEADERTYPE *);
    OMX_ERRORTYPE (*EmptyThisBuffer)(OMX_HANDLETYPE, OMX_BUFFERHEADERTYPE *);
    OMX_ERRORTYPE (*FillThisBuffer)(OMX_HANDLETYPE, OMX_BUFFERHEADERTYPE *);
    OMX_ERRORTYPE (*SetCallbacks)(OMX_HANDLETYPE, OMX_CALLBACKTYPE *, OMX_PTR);
    OMX_ERRORTYPE (*ComponentDeInit)(OMX_HANDLETYPE);
    OMX_ERRORTYPE (*UseEGLImage)(OMX_HANDLETYPE, OMX_BUFFERHEADERTYPE **, OMX_U32, OMX_PTR, void *);
    OMX_ERRORTYPE (*ComponentRoleEnum)(OMX_HANDLETYPE, OMX_U8 *, OMX_U32);
} OMX_COMPONENTTYPE;

typedef struct {
    OMX_STRING cMIMEType;
    OMX_PTR pNativeRender;
    OMX_U32 nFrameWidth;
    OMX_U32 nFrameHeight;
    OMX_S32 nStride;
    OMX_U32 nSliceHeight;
    OMX_U32 nBitrate;
    OMX_U32 xFramerate;
    OMX_BOOL bFlagErrorConcealment;
    OMX_U32 eCompressionFormat;
    OMX_U32 eColorFormat;
    OMX_PTR pNativeWindow;
} OMX_VIDEO_PORTDEFINITIONTYPE;

typedef struct {
    OMX_U32 nSize;
    OMX_VERSIONTYPE nVersion;
    OMX_U32 nPortIndex;
    OMX_U32 eDir;
    OMX_U32 nBufferCountActual;
    OMX_U32 nBufferCountMin;
    OMX_U32 nBufferSize;
    OMX_BOOL bEnabled;
    OMX_BOOL bPopulated;
    OMX_U32 eDomain;
    union { OMX_VIDEO_PORTDEFINITIONTYPE video; } format;  /* the video member is the largest of the union */
    OMX_BOOL bBuffersContiguous;
    OMX_U32 nBufferAlignment;
} OMX_PARAM_PORTDEFINITIONTYPE;

typedef struct {
    OMX_U32 nSize;
    OMX_VERSIONTYPE nVersion;
    OMX_U32 nPortIndex;
    OMX_U32 nIndex;
    OMX_U32 eCompressionFormat;
    OMX_U32 eColorFormat;
    OMX_U32 xFramerate;
} OMX_VIDEO_PARAM_PORTFORMATTYPE;

typedef struct {
    OMX_U32 nSize;
    OMX_VERSIONTYPE nVersion;
    OMX_U32 nPortIndex;
    OMX_U32 eProfile;
    OMX_U32 eLevel;
    OMX_U32 nProfileIndex;
} OMX_VIDEO_PARAM_PROFILELEVELTYPE;

typedef struct {
    OMX_U32 nSize;
    OMX_VERSIONTYPE nVersion;
    OMX_U8 cRole[128];
} OMX_PARAM_COMPONENTROLETYPE;

typedef struct {
    OMX_U32 nSize;
    OMX_VERSIONTYPE nVersion;
    OMX_U32 nPorts;
    OMX_U32 nStartPortNumber;
} OMX_PORT_PARAM_TYPE;

typedef struct {
    OMX_U32 nSize;
    OMX_VERSIONTYPE nVersion;
    OMX_U32 nPortIndex;
    OMX_S32 nLeft;
    OMX_S32 nTop;
    OMX_U32 nWidth;
    OMX_U32 nHeight;
} OMX_CONFIG_RECTTYPE;

/* layout checks for the 32-bit ARM build (the only one shipped) */
#if defined(__arm__)
_Static_assert(sizeof(OMX_BUFFERHEADERTYPE) == 80, "OMX_BUFFERHEADERTYPE");
_Static_assert(offsetof(OMX_BUFFERHEADERTYPE, nTimeStamp) == 56, "nTimeStamp");
_Static_assert(offsetof(OMX_BUFFERHEADERTYPE, nFlags) == 64, "nFlags");
_Static_assert(sizeof(OMX_PARAM_PORTDEFINITIONTYPE) == 96, "OMX_PARAM_PORTDEFINITIONTYPE");
_Static_assert(offsetof(OMX_COMPONENTTYPE, ComponentRoleEnum) == 84, "OMX_COMPONENTTYPE");
#endif
