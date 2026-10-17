#include "gif.h"
#define COMMENT_LENGTH_MAX 2048
#define INTERLACED_PASS_COUNT 4
#define MIN_DECODING_BUDGET (1 << 20)

static const uint_fast8_t INTERLACED_OFFSETS[] = {0, 4, 2, 1};
static const uint_fast8_t INTERLACED_JUMPS[] = {8, 8, 4, 2};

static bool updateGCB(GifInfo *info, uint_fast32_t *lastAllocatedGCBIndex) {
	if (*lastAllocatedGCBIndex < info->gifFilePtr->ImageCount) {
		GraphicsControlBlock *tmpInfos = reallocarray(info->controlBlock, info->gifFilePtr->ImageCount + 1, sizeof(GraphicsControlBlock));
		if (tmpInfos == NULL) {
			info->gifFilePtr->Error = D_GIF_ERR_NOT_ENOUGH_MEM;
			return false;
		}
		*lastAllocatedGCBIndex = info->gifFilePtr->ImageCount;
		info->controlBlock = tmpInfos;
		setGCBDefaults(&info->controlBlock[info->gifFilePtr->ImageCount]);
	}
	return true;
}

static GifWord visibleLength(GifWord offset, GifWord length, GifWord screenLength) {
	if (offset >= screenLength) {
		return 0;
	}
	return length < screenLength - offset ? length : screenLength - offset;
}

// Frames are cropped to the logical screen, nothing is drawn for those outside of it
static void cropToScreen(GifImageDesc *imageDesc, const GifInfo *info) {
	const GifWord width = visibleLength(imageDesc->Left, imageDesc->Width, info->originalWidth);
	const GifWord height = visibleLength(imageDesc->Top, imageDesc->Height, info->originalHeight);
	if (width == 0 || height == 0) {
		imageDesc->Left = 0;
		imageDesc->Top = 0;
		imageDesc->Width = 0;
		imageDesc->Height = 0;
	} else {
		imageDesc->Width = width;
		imageDesc->Height = height;
	}
}

static uint_fast8_t interlacedPass(uint_fast32_t row) {
	if (row % 8 == 0) {
		return 0;
	}
	if (row % 8 == 4) {
		return 1;
	}
	if (row % 4 == 2) {
		return 2;
	}
	return 3;
}

bool isFrameRowDecoded(const GifInfo *info, bool interlaced, uint_fast32_t row) {
	const uint_fast8_t pass = interlaced ? interlacedPass(row) : 0;
	return pass < info->decodedPassCount || (pass == info->decodedPassCount && row < info->decodedRowLimit);
}

bool isFrameFullyDecoded(const GifInfo *info) {
	return info->decodedPassCount == INTERLACED_PASS_COUNT;
}

/*
 * Rows of frames exceeding the screen need decoding even if they are not drawn: all of them in interlaced frames,
 * down to the last one within the screen otherwise. Frames needing much more than the screen area are not decoded,
 * as that could take seconds.
 */
static bool isWithinDecodingBudget(const GifInfo *info, const GifImageDesc *image, const GifImageDesc *visible) {
	const uint64_t rowCount = image->Interlace ? image->Height : visible->Height;
	const uint64_t pixelCount = (uint64_t) image->Width * rowCount;
	const uint64_t screenBudget = 4 * (uint64_t) info->originalWidth * info->originalHeight;
	const uint64_t budget = screenBudget > MIN_DECODING_BUDGET ? screenBudget : MIN_DECODING_BUDGET;
	return pixelCount <= budget;
}

/*
 * Decodes the frame row by row into rasterBits, keeping only its part within the screen, sampled with sampleSize.
 * Rows below the screen are skipped without decoding, only those of the last pass in interlaced frames. When decoding fails,
 * the rows decoded so far are kept and the rest of the image data is skipped. Frames over the decoding budget are skipped
 * whole.
 */
static void decodeFrame(GifInfo *info) {
	GifFileType *const gifFilePtr = info->gifFilePtr;
	const GifImageDesc image = gifFilePtr->Image;
	GifImageDesc visible = image;
	cropToScreen(&visible, info);
	const uint_fast32_t sampleSize = info->sampleSize;
	const uint_fast32_t rasterWidth = visible.Width / sampleSize;
	const uint_fast32_t rasterHeight = visible.Height / sampleSize;
	const uint_fast32_t newRasterSize = rasterWidth * rasterHeight;
	info->decodedFrameIndex = info->currentIndex;
	info->decodedPassCount = 0;
	info->decodedRowLimit = 0;
	if (newRasterSize == 0) {
		// Nothing to draw. The raster is not reallocated to size 0, which used to cause a double free (CVE-2019-11932).
		info->decodedPassCount = INTERLACED_PASS_COUNT;
		DGifSkipImageData(gifFilePtr);
		return;
	}
	if (!isWithinDecodingBudget(info, &image, &visible)) {
		gifFilePtr->Error = D_GIF_ERR_IMG_NOT_CONFINED;
		DGifSkipImageData(gifFilePtr);
		return;
	}
	if (newRasterSize > info->rasterSize) {
		void *tmpRasterBits = reallocarray(info->rasterBits, newRasterSize, sizeof(GifPixelType));
		if (tmpRasterBits == NULL) {
			gifFilePtr->Error = D_GIF_ERR_NOT_ENOUGH_MEM;
			DGifSkipImageData(gifFilePtr);
			return;
		}
		info->rasterBits = tmpRasterBits;
		info->rasterSize = newRasterSize;
	}

	// Rows needing neither cropping nor sampling are decoded directly into the raster
	const bool isDecodedInPlace = sampleSize == 1 && visible.Width == image.Width;
	GifPixelType *line = NULL;
	const uint_fast8_t passCount = image.Interlace ? INTERLACED_PASS_COUNT : 1;
	uint_fast8_t pass;
	for (pass = 0; pass < passCount; pass++) {
		const uint_fast32_t jump = image.Interlace ? INTERLACED_JUMPS[pass] : 1;
		uint_fast32_t row;
		for (row = image.Interlace ? INTERLACED_OFFSETS[pass] : 0; row < image.Height; row += jump) {
			if (pass == passCount - 1 && row >= visible.Height) {
				// The remaining rows are below the screen
				info->decodedPassCount = INTERLACED_PASS_COUNT;
				free(line);
				DGifSkipImageData(gifFilePtr);
				return;
			}
			const bool isRowKept = row < visible.Height && row % sampleSize == 0 && row / sampleSize < rasterHeight;
			GifPixelType *target;
			if (isRowKept && isDecodedInPlace) {
				target = info->rasterBits + row * rasterWidth;
			} else {
				if (line == NULL) {
					line = malloc(image.Width * sizeof(GifPixelType));
					if (line == NULL) {
						gifFilePtr->Error = D_GIF_ERR_NOT_ENOUGH_MEM;
						info->decodedPassCount = pass;
						info->decodedRowLimit = row;
						DGifSkipImageData(gifFilePtr);
						return;
					}
				}
				target = line;
			}
			if (DGifGetLine(gifFilePtr, target, image.Width) == GIF_ERROR) {
				info->decodedPassCount = pass;
				info->decodedRowLimit = row;
				free(line);
				DGifSkipImageData(gifFilePtr);
				return;
			}
			if (isRowKept && !isDecodedInPlace) {
				GifPixelType *const rasterRow = info->rasterBits + row / sampleSize * rasterWidth;
				uint_fast32_t x;
				for (x = 0; x < rasterWidth; x++) {
					rasterRow[x] = line[x * sampleSize];
				}
			}
		}
	}
	info->decodedPassCount = INTERLACED_PASS_COUNT;
	free(line);
	DGifSkipImageData(gifFilePtr);
}

void DDGifSlurp(GifInfo *info, bool decode, bool exitAfterFrame) {
	GifRecordType RecordType;
	GifByteType *ExtData;
	int ExtFunction;
	GifFileType *gifFilePtr;
	gifFilePtr = info->gifFilePtr;
	uint_fast32_t lastAllocatedGCBIndex = 0;
	if (decode && info->currentIndex != info->decodedFrameIndex) {
		// Nothing is drawn if the frame cannot be decoded at all. The last decoded frame keeps its pixels if it is drawn
		// again when the input has no more frames, e.g. because it could not be rewound after the last frame.
		info->decodedFrameIndex = info->currentIndex;
		info->decodedPassCount = 0;
		info->decodedRowLimit = 0;
	}
	do {
		if (DGifGetRecordType(gifFilePtr, &RecordType) == GIF_ERROR && gifFilePtr->Error != D_GIF_ERR_WRONG_RECORD) {
			break;
		}
		bool isInitialPass = !decode && !exitAfterFrame;
		if (RecordType == IMAGE_DESC_RECORD_TYPE) {
			if (DGifGetImageDesc(gifFilePtr, isInitialPass) == GIF_ERROR) {
				break;
			}

			if (isInitialPass) {
				cropToScreen(&gifFilePtr->SavedImages[gifFilePtr->ImageCount - 1].ImageDesc, info);
				if (!updateGCB(info, &lastAllocatedGCBIndex)) {
					break;
				}
			}

			if (decode) {
				decodeFrame(info);
				return;
			} else {
				do {
					if (DGifGetCodeNext(gifFilePtr, &ExtData) == GIF_ERROR) {
						break;
					}
				} while (ExtData != NULL);
				if (exitAfterFrame) {
					return;
				}
			}
		} else if (RecordType == EXTENSION_RECORD_TYPE) {
			if (DGifGetExtension(gifFilePtr, &ExtFunction, &ExtData) == GIF_ERROR) {
				break;
			}
			if (isInitialPass) {
				updateGCB(info, &lastAllocatedGCBIndex);
				if (readExtensions(ExtFunction, &ExtData, info) == GIF_ERROR) {
					break;
				}
			}
			while (ExtData != NULL) {
				if (DGifGetExtensionNext(gifFilePtr, &ExtData) == GIF_ERROR) {
					break;
				}
				// Only the first sub-block of a graphic control extension holds the control block
				if (isInitialPass && ExtFunction != GRAPHICS_EXT_FUNC_CODE && readExtensions(ExtFunction, &ExtData, info) == GIF_ERROR) {
					break;
				}
			}
		}
	} while (RecordType != TERMINATE_RECORD_TYPE);

	info->rewindFunction(info);
}

// The loop count sub-block is read here, so ExtData is advanced past it for the caller
static int readExtensions(int ExtFunction, GifByteType **ExtDataPtr, GifInfo *info) {
	GifByteType *ExtData = *ExtDataPtr;
	if (ExtData == NULL) {
		return GIF_OK;
	}
	if (ExtFunction == GRAPHICS_EXT_FUNC_CODE) {
		// Like in Firefox, a malformed extension does not reject the file: bytes after the first 4 are ignored.
		// An extension shorter than that is ignored, which is lenient on our part: Firefox reads the missing bytes
		// from what follows
		if (ExtData[0] < 4) {
			return GIF_OK;
		}
		GraphicsControlBlock *GCB = &info->controlBlock[info->gifFilePtr->ImageCount];
		if (DGifExtensionToGCB(4, ExtData + 1, GCB) == GIF_ERROR) {
			return GIF_ERROR;
		}

		GCB->DelayTime = GCB->DelayTime > 1 ? GCB->DelayTime * 10 : DEFAULT_FRAME_DURATION_MS;
	} else if (ExtFunction == COMMENT_EXT_FUNC_CODE) {
		if (getComment(ExtData, info) == GIF_ERROR) {
			info->gifFilePtr->Error = D_GIF_ERR_NOT_ENOUGH_MEM;
			return GIF_ERROR;
		}
	} else if (ExtFunction == APPLICATION_EXT_FUNC_CODE) {
		char const *string = (char const *) (ExtData + 1);
		if (strncmp("NETSCAPE2.0", string, ExtData[0]) == 0
			|| strncmp("ANIMEXTS1.0", string, ExtData[0]) == 0) {
			if (DGifGetExtensionNext(info->gifFilePtr, ExtDataPtr) == GIF_ERROR) {
				return GIF_ERROR;
			}
			ExtData = *ExtDataPtr;
			if (ExtData && ExtData[0] == 3 && ExtData[1] == 1) {
				uint_fast16_t loopCount = (uint_fast16_t) (ExtData[2] + (ExtData[3] << 8));
				if (loopCount) {
					loopCount++;
				}
				info->loopCount = loopCount;
			}
		}
	}
	return GIF_OK;
}

static int getComment(GifByteType *Bytes, GifInfo *info) {
	unsigned int length = (unsigned int) Bytes[0];
	size_t offset = info->comment != NULL ? strlen(info->comment) : 0;
	unsigned int newLength = length + offset + 1;
	if (newLength > COMMENT_LENGTH_MAX) {
		return GIF_OK;
	}
	char *ret = reallocarray(info->comment, newLength, sizeof(char));
	if (ret != NULL) {
		memcpy(ret + offset, &Bytes[1], length);
		ret[length + offset] = 0;
		info->comment = ret;
		return GIF_OK;
	}
	info->gifFilePtr->Error = D_GIF_ERR_NOT_ENOUGH_MEM;
	return GIF_ERROR;
}
